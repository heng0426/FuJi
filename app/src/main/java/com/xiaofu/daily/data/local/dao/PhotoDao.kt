package com.xiaofu.daily.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.xiaofu.daily.data.local.entity.RecordPhotoEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {

    @Insert
    suspend fun insertAll(photos: List<RecordPhotoEntity>)

    @Query("DELETE FROM record_photos WHERE record_id = :recordId")
    suspend fun deleteByRecordId(recordId: Long)

    @Query("SELECT * FROM record_photos WHERE record_id = :recordId ORDER BY sort_order ASC")
    fun observeByRecord(recordId: Long): Flow<List<RecordPhotoEntity>>

    @Query("SELECT * FROM record_photos WHERE record_id = :recordId ORDER BY sort_order ASC")
    suspend fun getByRecordId(recordId: Long): List<RecordPhotoEntity>

    /** 照片墙批量读取：多条记录的照片，按记录与排序返回 */
    @Query("SELECT * FROM record_photos WHERE record_id IN (:recordIds) ORDER BY record_id ASC, sort_order ASC")
    suspend fun getByRecordIds(recordIds: List<Long>): List<RecordPhotoEntity>

    /** 批量订阅多条记录的照片（供时间线碎碎念缩略图条实时刷新） */
    @Query("SELECT * FROM record_photos WHERE record_id IN (:recordIds) ORDER BY record_id ASC, sort_order ASC")
    fun observeByRecordIds(recordIds: List<Long>): Flow<List<RecordPhotoEntity>>

    /** 仅未删除记录引用的照片文件名（供备份与同步缺口检测） */
    @Query(
        "SELECT DISTINCT p.file_name FROM record_photos p " +
            "INNER JOIN records r ON p.record_id = r.id WHERE r.deleted_at IS NULL",
    )
    suspend fun getActiveReferencedFileNames(): List<String>

    // ---- 备份/恢复 ----

    @Query("SELECT * FROM record_photos ORDER BY id ASC")
    suspend fun getAll(): List<RecordPhotoEntity>

    @Query("DELETE FROM record_photos")
    suspend fun deleteAll()
}
