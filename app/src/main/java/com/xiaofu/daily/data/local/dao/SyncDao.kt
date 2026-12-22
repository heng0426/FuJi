package com.xiaofu.daily.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.xiaofu.daily.data.local.entity.SyncPeerEntity
import com.xiaofu.daily.data.local.entity.SyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncDao {

    // ---- local_seq ----

    @Query("INSERT OR IGNORE INTO sync_state (id, local_seq) VALUES (1, 0)")
    suspend fun ensureState()

    @Query("UPDATE sync_state SET local_seq = local_seq + 1 WHERE id = 1")
    suspend fun incrementLocalSeq()

    @Query("SELECT local_seq FROM sync_state WHERE id = 1")
    suspend fun getLocalSeq(): Long?

    @Upsert
    suspend fun upsertState(state: SyncStateEntity)

    /** 必须在事务内调用，原子递增并返回新序号 */
    suspend fun nextLocalSeq(): Long {
        ensureState()
        incrementLocalSeq()
        return getLocalSeq() ?: 1L
    }

    suspend fun currentLocalSeq(): Long = getLocalSeq() ?: 0L

    // ---- 已配对设备 ----

    @Query("SELECT * FROM sync_peers ORDER BY paired_at ASC")
    fun observePeers(): Flow<List<SyncPeerEntity>>

    @Query("SELECT * FROM sync_peers ORDER BY paired_at ASC")
    suspend fun getPeers(): List<SyncPeerEntity>

    @Query("SELECT * FROM sync_peers WHERE device_id = :deviceId")
    suspend fun getPeer(deviceId: String): SyncPeerEntity?

    @Upsert
    suspend fun upsertPeer(peer: SyncPeerEntity)

    @Query("DELETE FROM sync_peers WHERE device_id = :deviceId")
    suspend fun deletePeer(deviceId: String)

    @Query("UPDATE sync_peers SET last_ip = :ip, last_port = :port WHERE device_id = :deviceId")
    suspend fun updatePeerEndpoint(deviceId: String, ip: String?, port: Int)

    @Query("UPDATE sync_peers SET device_name = :name WHERE device_id = :deviceId")
    suspend fun updatePeerName(deviceId: String, name: String)

    @Query(
        "UPDATE sync_peers SET last_remote_seq = :remoteSeq, last_synced_at = :syncedAt " +
            "WHERE device_id = :deviceId",
    )
    suspend fun updatePeerSyncProgress(deviceId: String, remoteSeq: Long, syncedAt: Long)

    @Query("UPDATE sync_peers SET last_remote_seq = 0")
    suspend fun resetAllRemoteSeqs()
}
