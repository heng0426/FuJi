package com.xiaofu.daily.sync

import com.xiaofu.daily.data.SettingsKeys
import com.xiaofu.daily.data.local.model.RecordType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** 内存模拟存储：复用生产 SyncMergeRules 与 SyncSettingsPolicy，用于验证 N 机合并语义 */
class InMemorySyncStore(
    val deviceId: String,
    private val photoExists: (String) -> Boolean = { true },
) : SyncStore {
    var seq = 0L
    private val recordSeq = HashMap<String, Long>()
    val records = LinkedHashMap<String, SyncRecordPayload>()

    var profile: SyncProfilePayload? = null
    private var profileSeq = 0L

    private val tagSeq = HashMap<String, Long>()
    val tags = LinkedHashMap<String, SyncTagPayload>()

    private val settingSeq = HashMap<String, Long>()
    val settings = LinkedHashMap<String, SyncSettingPayload>()

    fun putLocalRecord(record: SyncRecordPayload) {
        seq++
        records[record.syncId] = record
        recordSeq[record.syncId] = seq
    }

    fun putLocalProfile(p: SyncProfilePayload, bumpSeq: Boolean = true) {
        profile = p
        if (bumpSeq) {
            seq++
            profileSeq = seq
        }
    }

    fun putLocalTag(t: SyncTagPayload, bumpSeq: Boolean = true) {
        tags[t.name] = t
        if (bumpSeq) {
            seq++
            tagSeq[t.name] = seq
        }
    }

    fun putLocalSetting(s: SyncSettingPayload, bumpSeq: Boolean = true) {
        settings[s.key] = s
        if (bumpSeq && SyncSettingsPolicy.isSynced(s.key)) {
            seq++
            settingSeq[s.key] = seq
        }
    }

    override suspend fun currentLocalSeq(): Long = seq

    override suspend fun buildDelta(sinceSeq: Long, limit: Int): SyncDeltaPayload {
        val recList = recordSeq.entries
            .filter { it.value > sinceSeq }
            .sortedBy { it.value }
            .take(limit)
            .mapNotNull { records[it.key] }
        val prof = profile?.takeIf { profileSeq > sinceSeq }
        val tagList = tagSeq.entries.filter { it.value > sinceSeq }.mapNotNull { tags[it.key] }
        val setList = settingSeq.entries
            .filter { it.value > sinceSeq && SyncSettingsPolicy.isSynced(it.key) }
            .mapNotNull { settings[it.key] }
        return SyncDeltaPayload(recList, prof, tagList, setList, seq)
    }

    override suspend fun applyDelta(delta: SyncDeltaPayload): SyncApplyStats {
        var ins = 0
        var upd = 0
        var del = 0
        var profUpd = false
        var tagUpd = 0
        var setUpd = 0
        for (r in delta.records) {
            val local = records[r.syncId]
            when (SyncMergeRules.decideRecord(local, r)) {
                SyncMergeRules.RecordAction.SKIP -> Unit
                SyncMergeRules.RecordAction.INSERT -> {
                    seq++
                    records[r.syncId] = r
                    recordSeq[r.syncId] = seq
                    if (r.deletedAt == null) ins++
                }
                SyncMergeRules.RecordAction.UPDATE -> {
                    seq++
                    records[r.syncId] = r
                    recordSeq[r.syncId] = seq
                    when {
                        local!!.deletedAt == null && r.deletedAt != null -> del++
                        local.deletedAt != null && r.deletedAt == null -> ins++
                        r.deletedAt == null -> upd++
                    }
                }
            }
        }
        delta.profile?.let { remote ->
            if (SyncMergeRules.shouldApplyProfile(profile, remote)) {
                seq++
                profile = remote
                profileSeq = seq
                profUpd = true
            }
        }
        for (remote in delta.tags) {
            if (SyncMergeRules.shouldApplyTag(tags[remote.name], remote)) {
                seq++
                tags[remote.name] = remote
                tagSeq[remote.name] = seq
                tagUpd++
            }
        }
        for (remote in delta.settings) {
            if (SyncMergeRules.shouldApplySetting(settings[remote.key], remote)) {
                seq++
                settings[remote.key] = remote
                settingSeq[remote.key] = seq
                setUpd++
            }
        }
        return SyncApplyStats(ins, upd, del, profUpd, tagUpd, setUpd)
    }

    override suspend fun missingPhotoNames(): List<String> = buildList {
        records.values.filter { it.deletedAt == null }.forEach { r ->
            r.photos.forEach { if (!photoExists(it.fileName) && it.fileName !in this) add(it.fileName) }
        }
        profile?.photoFile?.let { if (!photoExists(it) && it !in this) add(it) }
    }
}

class SyncMergeEngineTest {

    private fun water(
        syncId: String,
        ml: Int,
        updatedAt: Long,
        updatedBy: String,
        deletedAt: Long? = null,
    ) = SyncRecordPayload(
        syncId = syncId,
        type = RecordType.WATER,
        occurredAt = 1_700_000_000_000L,
        createdAt = 1_700_000_000_000L,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        sourceDeviceId = updatedBy,
        sourceDeviceName = "dev-$updatedBy",
        updatedByDeviceId = updatedBy,
        amountMl = ml,
    )

    @Test
    fun threeDeviceChainPropagatesWithoutEchoLoop() = runBlocking {
        val a = InMemorySyncStore("A")
        val b = InMemorySyncStore("B")
        val c = InMemorySyncStore("C")

        // A 新增 r1，随后编辑，再新增 r2 并软删除
        a.putLocalRecord(water("r1", 80, 100L, "A"))
        a.putLocalRecord(water("r1", 120, 200L, "A"))
        a.putLocalRecord(water("r2", 50, 150L, "A", deletedAt = 250L))

        // A -> B
        val ab = b.applyDelta(a.buildDelta(0L))
        assertEquals(1, ab.insertedRecords)
        assertEquals(120, b.records["r1"]?.amountMl)
        assertNotNull(b.records["r2"]?.deletedAt)

        // B -> C（链式传播 A 的记录）
        val bc = c.applyDelta(b.buildDelta(0L))
        assertEquals(1, bc.insertedRecords)
        assertEquals(120, c.records["r1"]?.amountMl)
        assertNotNull(c.records["r2"]?.deletedAt)

        // C -> A 回环必须零变更且不递增 A.seq
        val aSeqBefore = a.seq
        val ca = a.applyDelta(c.buildDelta(0L))
        assertEquals(0, ca.totalChanges)
        assertEquals(aSeqBefore, a.seq)
    }

    @Test
    fun concurrentEditResolvesDeterministicallyByTimeThenDeviceId() = runBlocking {
        val a = InMemorySyncStore("dev-a")
        val b = InMemorySyncStore("dev-b")

        // 相同 updatedAt 时字典序较大的 dev-b 胜出
        a.putLocalRecord(water("r1", 80, 500L, "dev-a"))
        b.putLocalRecord(water("r1", 90, 500L, "dev-b"))

        val deltaB = b.buildDelta(0L)
        val deltaA = a.buildDelta(0L)
        a.applyDelta(deltaB)
        b.applyDelta(deltaA)
        assertEquals(90, a.records["r1"]?.amountMl)
        assertEquals(90, b.records["r1"]?.amountMl)

        // 较新的 updatedAt 胜出（即使设备 ID 较小）
        a.putLocalRecord(water("r1", 110, 600L, "dev-a"))
        b.applyDelta(a.buildDelta(0L))
        assertEquals(110, b.records["r1"]?.amountMl)
    }

    @Test
    fun freshSeedDoesNotOverwritePrimaryProfileOrSettings() = runBlocking {
        val primary = InMemorySyncStore("A")
        val fresh = InMemorySyncStore("B")

        primary.putLocalProfile(SyncProfilePayload(name = "大橘", breed = "田园橘", updatedAt = 1000L, updatedByDeviceId = "A"))
        primary.putLocalSetting(SyncSettingPayload(SettingsKeys.DEWORM_INTERNAL_DAYS, "60", 1000L, "A"))
        primary.putLocalSetting(SyncSettingPayload(SettingsKeys.WATER_BOTTLE_LAST_LEFT, "250", 1100L, "A"))

        // 新机默认种子 updatedAt = 0
        fresh.putLocalProfile(SyncProfilePayload(name = "小福", updatedAt = 0L, updatedByDeviceId = ""), bumpSeq = false)
        fresh.putLocalSetting(SyncSettingPayload(SettingsKeys.DEWORM_INTERNAL_DAYS, "90", 0L, ""), bumpSeq = false)

        val stats = fresh.applyDelta(primary.buildDelta(0L))
        assertTrue(stats.profileUpdated)
        assertEquals("大橘", fresh.profile?.name)
        assertEquals("60", fresh.settings[SettingsKeys.DEWORM_INTERNAL_DAYS]?.value)
        assertEquals("250", fresh.settings[SettingsKeys.WATER_BOTTLE_LAST_LEFT]?.value)
    }

    @Test
    fun settingsWhitelistBlocksLocalPreferences() = runBlocking {
        val a = InMemorySyncStore("A")
        val b = InMemorySyncStore("B")

        a.putLocalSetting(SyncSettingPayload(SettingsKeys.NOTIFY_HOUR, "22", 1000L, "A"))
        a.putLocalSetting(SyncSettingPayload(SettingsKeys.TYPE_ORDER, "WATER,FOOD", 1000L, "A"))
        a.putLocalSetting(SyncSettingPayload(SettingsKeys.QUICK_ACTION_ORDER, "WEIGHT,WATER", 1000L, "A"))
        a.putLocalSetting(SyncSettingPayload(SettingsKeys.LAST_WATER_ML, "200", 1000L, "A"))
        a.putLocalSetting(SyncSettingPayload(SettingsKeys.MOMENT_TAGS, "[\"卖萌\",\"晒太阳\"]", 1000L, "A"))
        a.putLocalSetting(SyncSettingPayload(SettingsKeys.snackGramsKey("冻干"), "12", 1000L, "A"))

        val delta = a.buildDelta(0L)
        assertEquals(2, delta.settings.size)
        assertEquals(setOf(SettingsKeys.MOMENT_TAGS, SettingsKeys.snackGramsKey("冻干")), delta.settings.map { it.key }.toSet())

        // 即使伪造报文塞入非白名单键，接收端也必须忽略
        val spoofed = SyncDeltaPayload(
            settings = listOf(SyncSettingPayload(SettingsKeys.NOTIFY_HOUR, "23", 9999L, "A")),
            currentSeq = 10L,
        )
        b.applyDelta(spoofed)
        assertNull(b.settings[SettingsKeys.NOTIFY_HOUR])
        assertFalse(SyncSettingsPolicy.isSynced(SettingsKeys.NOTIFY_ENABLED))
        assertTrue(SyncSettingsPolicy.isSynced(SettingsKeys.WATER_BOWL_LAST_LEFT))
    }

    @Test
    fun manualAddressParserAcceptsValidIpv4AndRejectsInvalid() {
        assertEquals("192.168.1.10" to 45679, SyncCoordinator.parseManualAddress("192.168.1.10"))
        assertEquals("192.168.1.10" to 50000, SyncCoordinator.parseManualAddress(" 192.168.1.10:50000 "))
        assertNull(SyncCoordinator.parseManualAddress("999.1.1.1:45679"))
        assertNull(SyncCoordinator.parseManualAddress("192.168.1.10:70000"))
        assertNull(SyncCoordinator.parseManualAddress("not-an-ip"))
    }
}
