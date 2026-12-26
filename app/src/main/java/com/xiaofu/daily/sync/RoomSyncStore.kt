package com.xiaofu.daily.sync

import androidx.room.withTransaction
import com.xiaofu.daily.data.local.XiaoFuDatabase
import com.xiaofu.daily.data.local.entity.AnomalyTagEntity
import com.xiaofu.daily.data.local.entity.ProfileEntity
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.entity.RecordPhotoEntity
import com.xiaofu.daily.data.local.entity.SettingEntity
import java.io.File

/**
 * Room 实现的 SyncStore：
 * - buildDelta 严格按 local_seq 游标导出增量（含软删除墓碑），仅附带同步白名单设置；
 * - applyDelta 在单个 SQLite 事务内按 LWW 合入，保留源设备的 (updatedAt, updatedByDeviceId)，
 *   无变化（no-op）绝不递增 local_seq，彻底防止 A→B→C→A 回声死循环。
 */
class RoomSyncStore(
    private val db: XiaoFuDatabase,
    private val photoDir: File,
) : SyncStore {

    override suspend fun currentLocalSeq(): Long = db.syncDao().currentLocalSeq()

    override suspend fun buildDelta(sinceSeq: Long, limit: Int): SyncDeltaPayload {
        // 先读取当前 seq 作为一致上界；若写入并发发生，下一轮同步会继续拉取新增 seq
        val currentSeq = db.syncDao().currentLocalSeq()
        val records = db.recordDao().getChangedSince(sinceSeq, limit)
        val photoMap = if (records.isEmpty()) {
            emptyMap()
        } else {
            db.photoDao().getByRecordIds(records.map { it.id }).groupBy { it.recordId }
        }
        val recordPayloads = records.map { rec ->
            val photos = if (rec.deletedAt != null) {
                emptyList()
            } else {
                photoMap[rec.id].orEmpty().map { p ->
                    val f = File(photoDir, p.fileName)
                    val hash = if (f.isFile) runCatching { SyncPhotoFiles.sha256Hex(f) }.getOrNull() else null
                    SyncPhotoRef(p.fileName, p.sortOrder, hash)
                }
            }
            rec.toSyncPayload(photos)
        }

        val profile = db.profileDao().getProfile()
            ?.takeIf { it.localSeq > sinceSeq && it.localSeq <= currentSeq }
            ?.let { p ->
                val hash = p.photoFile?.let { name ->
                    val f = File(photoDir, name)
                    if (f.isFile) runCatching { SyncPhotoFiles.sha256Hex(f) }.getOrNull() else null
                }
                SyncProfilePayload(
                    name = p.name,
                    birthdayDay = p.birthdayDay,
                    breed = p.breed,
                    gender = p.gender,
                    photoFile = p.photoFile,
                    photoSha256 = hash,
                    createdAt = p.createdAt,
                    updatedAt = p.updatedAt,
                    updatedByDeviceId = p.updatedByDeviceId,
                )
            }

        val tags = db.anomalyTagDao().getChangedSince(sinceSeq)
            .filter { !it.isPreset && it.localSeq <= currentSeq }
            .map { t ->
                SyncTagPayload(
                    name = t.name,
                    isPreset = t.isPreset,
                    sortOrder = t.sortOrder,
                    updatedAt = t.updatedAt,
                    deletedAt = t.deletedAt,
                    updatedByDeviceId = t.updatedByDeviceId,
                )
            }

        val settings = db.settingsDao().getChangedSince(sinceSeq)
            .filter { SyncSettingsPolicy.isSynced(it.key) && it.localSeq <= currentSeq }
            .map { s ->
                SyncSettingPayload(
                    key = s.key,
                    value = s.value,
                    updatedAt = s.updatedAt,
                    updatedByDeviceId = s.updatedByDeviceId,
                )
            }

        // 若记录超过单页上限，currentSeq 取本页最大 local_seq 以保证不漏拉后续记录
        val effectiveSeq = if (records.size >= limit) {
            records.maxOf { it.localSeq }
        } else {
            currentSeq
        }

        return SyncDeltaPayload(
            records = recordPayloads,
            profile = profile,
            tags = tags,
            settings = settings,
            currentSeq = effectiveSeq,
        )
    }

    override suspend fun applyDelta(delta: SyncDeltaPayload): SyncApplyStats {
        if (delta.records.isEmpty() && delta.profile == null && delta.tags.isEmpty() && delta.settings.isEmpty()) {
            return SyncApplyStats()
        }
        return db.withTransaction {
            val recordDao = db.recordDao()
            val photoDao = db.photoDao()
            val profileDao = db.profileDao()
            val tagDao = db.anomalyTagDao()
            val settingsDao = db.settingsDao()
            val syncDao = db.syncDao()

            var inserted = 0
            var updated = 0
            var deleted = 0
            var profileUpdated = false
            var tagsUpdated = 0
            var settingsUpdated = 0

            // 1. 记录 + 照片子列表
            for (remote in delta.records) {
                val local = recordDao.getBySyncId(remote.syncId)
                when (SyncMergeRules.decideRecord(local?.toSyncPayload(emptyList()), remote)) {
                    SyncMergeRules.RecordAction.SKIP -> continue
                    SyncMergeRules.RecordAction.INSERT -> {
                        val seq = syncDao.nextLocalSeq()
                        val newId = recordDao.insert(remote.toEntity(id = 0L, localSeq = seq))
                        if (remote.deletedAt == null && remote.photos.isNotEmpty()) {
                            photoDao.insertAll(
                                remote.photos.mapIndexed { idx, p ->
                                    RecordPhotoEntity(recordId = newId, fileName = p.fileName, sortOrder = p.sortOrder.takeIf { it >= 0 } ?: idx)
                                },
                            )
                        }
                        // 新合入的墓碑不计入「新增」用户提示
                        if (remote.deletedAt == null) inserted++
                    }

                    SyncMergeRules.RecordAction.UPDATE -> {
                        val target = local!!
                        val seq = syncDao.nextLocalSeq()
                        recordDao.update(remote.toEntity(id = target.id, localSeq = seq))
                        if (remote.deletedAt == null) {
                            photoDao.deleteByRecordId(target.id)
                            if (remote.photos.isNotEmpty()) {
                                photoDao.insertAll(
                                    remote.photos.mapIndexed { idx, p ->
                                        RecordPhotoEntity(
                                            recordId = target.id,
                                            fileName = p.fileName,
                                            sortOrder = p.sortOrder.takeIf { it >= 0 } ?: idx,
                                        )
                                    },
                                )
                            }
                        }
                        when {
                            target.deletedAt == null && remote.deletedAt != null -> deleted++
                            target.deletedAt != null && remote.deletedAt == null -> inserted++
                            remote.deletedAt == null -> updated++
                        }
                    }
                }
            }

            // 2. 宠物档案
            delta.profile?.let { remote ->
                val local = profileDao.getProfile()
                val localPayload = local?.let {
                    SyncProfilePayload(
                        name = it.name,
                        birthdayDay = it.birthdayDay,
                        breed = it.breed,
                        gender = it.gender,
                        photoFile = it.photoFile,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt,
                        updatedByDeviceId = it.updatedByDeviceId,
                    )
                }
                if (SyncMergeRules.shouldApplyProfile(localPayload, remote)) {
                    val seq = syncDao.nextLocalSeq()
                    profileDao.upsert(
                        ProfileEntity(
                            id = 1L,
                            name = remote.name,
                            birthdayDay = remote.birthdayDay,
                            breed = remote.breed,
                            gender = remote.gender,
                            photoFile = remote.photoFile,
                            createdAt = local?.createdAt?.takeIf { it > 0L } ?: remote.createdAt,
                            updatedAt = remote.updatedAt,
                            updatedByDeviceId = remote.updatedByDeviceId,
                            localSeq = seq,
                        ),
                    )
                    profileUpdated = true
                }
            }

            // 3. 自定义异常标签
            for (remote in delta.tags) {
                val local = tagDao.getByName(remote.name)
                val localPayload = local?.let {
                    SyncTagPayload(
                        name = it.name,
                        isPreset = it.isPreset,
                        sortOrder = it.sortOrder,
                        updatedAt = it.updatedAt,
                        deletedAt = it.deletedAt,
                        updatedByDeviceId = it.updatedByDeviceId,
                    )
                }
                if (!SyncMergeRules.shouldApplyTag(localPayload, remote)) continue
                val seq = syncDao.nextLocalSeq()
                if (local == null) {
                    tagDao.insert(
                        AnomalyTagEntity(
                            name = remote.name,
                            isPreset = false,
                            sortOrder = tagDao.maxSortOrder() + 1,
                            updatedAt = remote.updatedAt,
                            deletedAt = remote.deletedAt,
                            updatedByDeviceId = remote.updatedByDeviceId,
                            localSeq = seq,
                        ),
                    )
                } else {
                    tagDao.update(
                        local.copy(
                            updatedAt = remote.updatedAt,
                            deletedAt = remote.deletedAt,
                            updatedByDeviceId = remote.updatedByDeviceId,
                            localSeq = seq,
                        ),
                    )
                }
                tagsUpdated++
            }

            // 4. 白名单 settings
            for (remote in delta.settings) {
                if (!SyncSettingsPolicy.isSynced(remote.key)) continue
                val local = settingsDao.getRow(remote.key)
                val localPayload = local?.let {
                    SyncSettingPayload(it.key, it.value, it.updatedAt, it.updatedByDeviceId)
                }
                if (!SyncMergeRules.shouldApplySetting(localPayload, remote)) continue
                val seq = syncDao.nextLocalSeq()
                settingsDao.put(
                    SettingEntity(
                        key = remote.key,
                        value = remote.value,
                        updatedAt = remote.updatedAt,
                        updatedByDeviceId = remote.updatedByDeviceId,
                        localSeq = seq,
                    ),
                )
                settingsUpdated++
            }

            SyncApplyStats(
                insertedRecords = inserted,
                updatedRecords = updated,
                deletedRecords = deleted,
                profileUpdated = profileUpdated,
                tagsUpdated = tagsUpdated,
                settingsUpdated = settingsUpdated,
            )
        }
    }

    override suspend fun missingPhotoNames(): List<String> {
        val referenced = LinkedHashSet<String>()
        referenced.addAll(db.photoDao().getActiveReferencedFileNames())
        db.profileDao().getProfile()?.photoFile?.let { referenced.add(it) }
        return referenced.filter { name ->
            SyncPhotoFiles.isValidName(name) && !File(photoDir, name).isFile
        }
    }

    private fun RecordEntity.toSyncPayload(photos: List<SyncPhotoRef>) = SyncRecordPayload(
        syncId = syncId,
        petId = petId,
        type = type,
        occurredAt = occurredAt,
        note = note,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        sourceDeviceId = sourceDeviceId,
        sourceDeviceName = sourceDeviceName,
        updatedByDeviceId = updatedByDeviceId,
        amountMl = amountMl,
        mealKind = mealKind,
        servingCount = servingCount,
        gramsPerServing = gramsPerServing,
        totalGrams = totalGrams,
        snackType = snackType,
        weightGrams = weightGrams,
        dewormKind = dewormKind,
        medicine = medicine,
        nextDueDate = nextDueDate,
        vaccineName = vaccineName,
        anomalyCategory = anomalyCategory,
        severity = severity,
        vetHospital = vetHospital,
        vetDoctor = vetDoctor,
        vetDiagnosis = vetDiagnosis,
        vetCostYuan = vetCostYuan,
        brushCooperation = brushCooperation,
        brushToothpaste = brushToothpaste,
        brushMouthStatus = brushMouthStatus,
        momentTags = momentTags,
        photos = photos,
    )

    private fun SyncRecordPayload.toEntity(id: Long, localSeq: Long) = RecordEntity(
        id = id,
        petId = petId,
        type = type,
        occurredAt = occurredAt,
        note = note,
        createdAt = createdAt,
        updatedAt = updatedAt,
        syncId = syncId,
        deletedAt = deletedAt,
        sourceDeviceId = sourceDeviceId,
        sourceDeviceName = sourceDeviceName,
        updatedByDeviceId = updatedByDeviceId,
        localSeq = localSeq,
        amountMl = amountMl,
        mealKind = mealKind,
        servingCount = servingCount,
        gramsPerServing = gramsPerServing,
        totalGrams = totalGrams,
        snackType = snackType,
        weightGrams = weightGrams,
        dewormKind = dewormKind,
        medicine = medicine,
        nextDueDate = nextDueDate,
        vaccineName = vaccineName,
        anomalyCategory = anomalyCategory,
        severity = severity,
        vetHospital = vetHospital,
        vetDoctor = vetDoctor,
        vetDiagnosis = vetDiagnosis,
        vetCostYuan = vetCostYuan,
        brushCooperation = brushCooperation,
        brushToothpaste = brushToothpaste,
        brushMouthStatus = brushMouthStatus,
        momentTags = momentTags,
    )
}
