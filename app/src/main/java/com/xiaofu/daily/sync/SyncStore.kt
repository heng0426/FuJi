package com.xiaofu.daily.sync

/**
 * 同步合并引擎的存储抽象：生产环境由 RoomSyncStore 实现，JVM 单测用内存假实现验证 N 机链式合并。
 */
interface SyncStore {
    suspend fun currentLocalSeq(): Long
    suspend fun buildDelta(sinceSeq: Long, limit: Int = DEFAULT_DELTA_LIMIT): SyncDeltaPayload
    suspend fun applyDelta(delta: SyncDeltaPayload): SyncApplyStats
    suspend fun missingPhotoNames(): List<String>

    companion object {
        const val DEFAULT_DELTA_LIMIT = 2000
    }
}

/**
 * 无状态合并辅助器：供内存单测与 RoomSyncStore 复用相同的 LWW 与白名单规则。
 */
object SyncMergeRules {

    enum class RecordAction {
        INSERT,
        UPDATE,
        SKIP,
    }

    fun decideRecord(
        local: SyncRecordPayload?,
        remote: SyncRecordPayload,
    ): RecordAction {
        if (local == null) return RecordAction.INSERT
        return if (
            remoteWinsLww(
                remoteUpdatedAt = remote.updatedAt,
                remoteUpdatedBy = remote.updatedByDeviceId,
                localUpdatedAt = local.updatedAt,
                localUpdatedBy = local.updatedByDeviceId,
            )
        ) {
            RecordAction.UPDATE
        } else {
            RecordAction.SKIP
        }
    }

    fun shouldApplyProfile(local: SyncProfilePayload?, remote: SyncProfilePayload): Boolean {
        if (local == null) return true
        return remoteWinsLww(
            remoteUpdatedAt = remote.updatedAt,
            remoteUpdatedBy = remote.updatedByDeviceId,
            localUpdatedAt = local.updatedAt,
            localUpdatedBy = local.updatedByDeviceId,
        )
    }

    fun shouldApplyTag(local: SyncTagPayload?, remote: SyncTagPayload): Boolean {
        if (remote.isPreset) return false
        if (local == null) return true
        if (local.isPreset) return false
        return remoteWinsLww(
            remoteUpdatedAt = remote.updatedAt,
            remoteUpdatedBy = remote.updatedByDeviceId,
            localUpdatedAt = local.updatedAt,
            localUpdatedBy = local.updatedByDeviceId,
        )
    }

    fun shouldApplySetting(local: SyncSettingPayload?, remote: SyncSettingPayload): Boolean {
        if (!SyncSettingsPolicy.isSynced(remote.key)) return false
        if (local == null) return true
        return remoteWinsLww(
            remoteUpdatedAt = remote.updatedAt,
            remoteUpdatedBy = remote.updatedByDeviceId,
            localUpdatedAt = local.updatedAt,
            localUpdatedBy = local.updatedByDeviceId,
        )
    }
}
