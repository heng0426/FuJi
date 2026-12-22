package com.xiaofu.daily.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** 已配对的信任设备；不随 BackupManager 业务备份导出 */
@Entity(tableName = "sync_peers")
data class SyncPeerEntity(
    @PrimaryKey
    @ColumnInfo(name = "device_id")
    val deviceId: String,
    @ColumnInfo(name = "device_name")
    val deviceName: String,
    @ColumnInfo(name = "shared_secret_b64")
    val sharedSecretB64: String,
    @ColumnInfo(name = "last_ip")
    val lastIp: String? = null,
    @ColumnInfo(name = "last_port", defaultValue = "45679")
    val lastPort: Int = DEFAULT_PORT,
    @ColumnInfo(name = "last_remote_seq", defaultValue = "0")
    val lastRemoteSeq: Long = 0L,
    @ColumnInfo(name = "last_synced_at", defaultValue = "0")
    val lastSyncedAt: Long = 0L,
    @ColumnInfo(name = "paired_at")
    val pairedAt: Long,
) {
    companion object {
        const val DEFAULT_PORT = 45679
    }
}

/** 单行本地单调变更序号（id 固定 1），用于驱动 N 机无漏增量同步 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = 1,
    @ColumnInfo(name = "local_seq", defaultValue = "0")
    val localSeq: Long = 0L,
)
