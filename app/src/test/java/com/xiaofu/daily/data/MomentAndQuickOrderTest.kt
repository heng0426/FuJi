package com.xiaofu.daily.data

import com.xiaofu.daily.data.local.model.QuickAction
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.data.local.model.decodeMomentTags
import com.xiaofu.daily.data.local.model.encodeMomentTags
import com.xiaofu.daily.data.local.model.parseQuickActionOrder
import com.xiaofu.daily.data.local.model.serializeQuickActionOrder
import com.xiaofu.daily.sync.SimpleJson
import com.xiaofu.daily.sync.SyncPhotoRef
import com.xiaofu.daily.sync.SyncRecordPayload
import com.xiaofu.daily.sync.SyncSettingsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentAndQuickOrderTest {

    @Test
    fun momentTagsCodecRoundTripsAndSanitizes() {
        assertNull(encodeMomentTags(emptyList()))
        assertNull(encodeMomentTags(listOf("  ", "\t")))
        assertEquals(emptyList<String>(), decodeMomentTags(null))
        assertEquals(emptyList<String>(), decodeMomentTags(""))
        assertEquals(emptyList<String>(), decodeMomentTags("not-json"))

        val input = listOf(" 卖萌 ", "睡觉", "卖萌", "含\"引号\"\\斜杠,逗号", "贴贴")
        val encoded = encodeMomentTags(input)
        assertEquals(listOf("卖萌", "睡觉", "含\"引号\"\\斜杠,逗号", "贴贴"), decodeMomentTags(encoded))
    }

    @Test
    fun quickActionOrderDefaultsAndRecoversFromPartialOrInvalidInput() {
        val defaults = parseQuickActionOrder(null)
        assertEquals(QuickAction.entries.size, defaults.size)
        assertEquals(listOf(QuickAction.WATER, QuickAction.BRUSH, QuickAction.SNACK), defaults.take(3))

        val partial = parseQuickActionOrder("ANOMALY, WEIGHT, UNKNOWN, WEIGHT, MAIN_FOOD")
        assertEquals(QuickAction.entries.size, partial.size)
        assertEquals(listOf(QuickAction.ANOMALY, QuickAction.WEIGHT, QuickAction.MAIN_FOOD), partial.take(3))
        assertEquals(QuickAction.entries.toSet(), partial.toSet())

        val reversed = QuickAction.entries.reversed()
        val serialized = serializeQuickActionOrder(reversed)
        assertEquals(reversed, parseQuickActionOrder(serialized))
    }

    @Test
    fun syncSettingsPolicySeparatesMomentTagsAndQuickOrder() {
        assertTrue(SyncSettingsPolicy.isSynced(SettingsKeys.MOMENT_TAGS))
        assertFalse(SyncSettingsPolicy.isSynced(SettingsKeys.QUICK_ACTION_ORDER))
    }

    @Test
    fun syncRecordPayloadRoundTripsMomentRecord() {
        val tagsJson = encodeMomentTags(listOf("卖萌", "贴贴"))
        val payload = SyncRecordPayload(
            syncId = "moment-sync-1",
            type = RecordType.MOMENT,
            occurredAt = 1_750_000_000_000L,
            note = "午后晒太阳睡成麻薯",
            createdAt = 1_750_000_000_000L,
            updatedAt = 1_750_000_001_000L,
            sourceDeviceId = "dev-a",
            sourceDeviceName = "测试手机",
            updatedByDeviceId = "dev-a",
            momentTags = tagsJson,
            photos = listOf(SyncPhotoRef("r_moment_1.jpg", 0, "abc123")),
        )

        val wire = SimpleJson.encode(payload.toMap())
        val restored = SyncRecordPayload.fromMap(SimpleJson.decodeObject(wire))
        assertEquals(RecordType.MOMENT, restored.type)
        assertEquals("午后晒太阳睡成麻薯", restored.note)
        assertEquals(listOf("卖萌", "贴贴"), decodeMomentTags(restored.momentTags))
        assertEquals(1, restored.photos.size)
        assertEquals("r_moment_1.jpg", restored.photos.first().fileName)
    }
}
