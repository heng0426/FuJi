package com.xiaofu.daily.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.xiaofu.daily.data.local.entity.AnomalyTagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AnomalyTagDao {

    @Query("SELECT * FROM anomaly_tags WHERE deleted_at IS NULL ORDER BY sort_order ASC, id ASC")
    fun observeAll(): Flow<List<AnomalyTagEntity>>

    @Query("SELECT * FROM anomaly_tags WHERE name = :name")
    suspend fun getByName(name: String): AnomalyTagEntity?

    @Query("SELECT * FROM anomaly_tags WHERE id = :id")
    suspend fun getById(id: Long): AnomalyTagEntity?

    @Query("SELECT * FROM anomaly_tags WHERE local_seq > :sinceSeq ORDER BY local_seq ASC")
    suspend fun getChangedSince(sinceSeq: Long): List<AnomalyTagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(tag: AnomalyTagEntity)

    @Insert
    suspend fun insert(tag: AnomalyTagEntity): Long

    @Update
    suspend fun update(tag: AnomalyTagEntity)

    /** 仅允许软删除自定义标签；预设标签的 is_preset = 1，不受影响 */
    @Query(
        "UPDATE anomaly_tags SET deleted_at = :deletedAt, updated_at = :updatedAt, " +
            "updated_by_device_id = :deviceId, local_seq = :localSeq WHERE id = :id AND is_preset = 0",
    )
    suspend fun softDeleteCustom(
        id: Long,
        deletedAt: Long,
        updatedAt: Long,
        deviceId: String,
        localSeq: Long,
    )

    @Query("SELECT COUNT(*) FROM anomaly_tags WHERE deleted_at IS NULL")
    suspend fun count(): Int

    @Query("SELECT IFNULL(MAX(sort_order), -1) FROM anomaly_tags")
    suspend fun maxSortOrder(): Int

    // ---- 备份/恢复 ----

    @Query("SELECT * FROM anomaly_tags ORDER BY id ASC")
    suspend fun getAll(): List<AnomalyTagEntity>

    /** 导入专用：携带显式 id 整体写入，须在 deleteAll 后调用 */
    @Insert
    suspend fun insertAll(tags: List<AnomalyTagEntity>)

    @Query("DELETE FROM anomaly_tags")
    suspend fun deleteAll()
}
