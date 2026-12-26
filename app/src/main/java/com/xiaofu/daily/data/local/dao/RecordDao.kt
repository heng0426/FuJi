package com.xiaofu.daily.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.DewormKind
import com.xiaofu.daily.data.local.model.MealKind
import com.xiaofu.daily.data.local.model.RecordType
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordDao {

    // ---- 基础增改删 ----

    @Insert
    suspend fun insert(record: RecordEntity): Long

    @Update
    suspend fun update(record: RecordEntity)

    @Query("DELETE FROM records WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM records WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: Long): RecordEntity?

    /** 内部/撤销/同步专用：含已软删除记录 */
    @Query("SELECT * FROM records WHERE id = :id")
    suspend fun getRawById(id: Long): RecordEntity?

    @Query("SELECT * FROM records WHERE sync_id = :syncId")
    suspend fun getBySyncId(syncId: String): RecordEntity?

    @Query("SELECT * FROM records WHERE sync_id IN (:syncIds)")
    suspend fun getBySyncIds(syncIds: List<String>): List<RecordEntity>

    /** 同步增量拉取：按本机单调 local_seq 升序取变更（含软删除墓碑） */
    @Query("SELECT * FROM records WHERE local_seq > :sinceSeq ORDER BY local_seq ASC LIMIT :limit")
    suspend fun getChangedSince(sinceSeq: Long, limit: Int): List<RecordEntity>

    @Query(
        "UPDATE records SET deleted_at = :deletedAt, updated_at = :updatedAt, " +
            "updated_by_device_id = :deviceId, local_seq = :localSeq WHERE id = :id",
    )
    suspend fun softDeleteById(
        id: Long,
        deletedAt: Long,
        updatedAt: Long,
        deviceId: String,
        localSeq: Long,
    )

    @Query(
        "UPDATE records SET deleted_at = NULL, updated_at = :updatedAt, " +
            "updated_by_device_id = :deviceId, local_seq = :localSeq WHERE id = :id",
    )
    suspend fun restoreById(
        id: Long,
        updatedAt: Long,
        deviceId: String,
        localSeq: Long,
    )

    // ---- 时间线 ----

    /** 某日记录（首页当日时间线、日历选日），倒序 */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND occurred_at >= :startMs AND occurred_at < :endMs " +
            "ORDER BY occurred_at DESC",
    )
    fun observeDay(startMs: Long, endMs: Long): Flow<List<RecordEntity>>

    /** keyset 分页：取早于 beforeMs 的最近 limit 条，供无限上滑 */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND occurred_at < :beforeMs " +
            "ORDER BY occurred_at DESC LIMIT :limit",
    )
    fun observeTimeline(beforeMs: Long, limit: Int): Flow<List<RecordEntity>>

    /** 带 id 兜底键的 keyset 分页（同一毫秒多条时不丢数据） */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL " +
            "AND (occurred_at < :beforeMs OR (occurred_at = :beforeMs AND id < :beforeId)) " +
            "ORDER BY occurred_at DESC, id DESC LIMIT :limit",
    )
    fun observeTimelinePage(beforeMs: Long, beforeId: Long, limit: Int): Flow<List<RecordEntity>>

    /** 日历月历标记：取区间内记录，由调用方按本地日期分组（规避 SQL 时区问题） */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND occurred_at >= :startMs AND occurred_at < :endMs " +
            "ORDER BY occurred_at ASC",
    )
    fun observeByRange(startMs: Long, endMs: Long): Flow<List<RecordEntity>>

    // ---- 记录页 ----

    @Query("SELECT * FROM records WHERE deleted_at IS NULL AND type = :type ORDER BY occurred_at DESC LIMIT :limit")
    fun observeByType(type: RecordType, limit: Int): Flow<List<RecordEntity>>

    /** 照片墙一次性读取：某类型全部未删除记录 */
    @Query("SELECT * FROM records WHERE deleted_at IS NULL AND type = :type ORDER BY occurred_at DESC")
    suspend fun getByType(type: RecordType): List<RecordEntity>

    /** 照片墙一次性读取：所有带照片且未删除的记录（按发生时间倒序） */
    @Query(
        "SELECT DISTINCT r.* FROM records r " +
            "INNER JOIN record_photos p ON p.record_id = r.id " +
            "WHERE r.deleted_at IS NULL ORDER BY r.occurred_at DESC",
    )
    suspend fun getActiveWithPhotos(): List<RecordEntity>

    // ---- 首页概览聚合 ----

    /** 今日喝水合计（无记录返回 0） */
    @Query(
        "SELECT IFNULL(SUM(amount_ml), 0) FROM records WHERE deleted_at IS NULL AND type = :type " +
            "AND occurred_at >= :startMs AND occurred_at < :endMs",
    )
    fun observeDayWaterMl(type: RecordType, startMs: Long, endMs: Long): Flow<Int>

    /** 今日喝水次数（概览卡副标题） */
    @Query(
        "SELECT COUNT(*) FROM records WHERE deleted_at IS NULL AND type = :type " +
            "AND occurred_at >= :startMs AND occurred_at < :endMs",
    )
    fun observeDayWaterCount(type: RecordType, startMs: Long, endMs: Long): Flow<Int>

    /** 今日进食汇总，按餐类分组 */
    @Query(
        "SELECT meal_kind AS meal_kind, " +
            "IFNULL(SUM(serving_count), 0) AS servings, " +
            "IFNULL(SUM(total_grams), 0) AS grams " +
            "FROM records WHERE deleted_at IS NULL AND type = :type AND occurred_at >= :startMs AND occurred_at < :endMs " +
            "GROUP BY meal_kind",
    )
    fun observeDayFoodSummary(
        type: RecordType,
        startMs: Long,
        endMs: Long,
    ): Flow<List<FoodDaySummary>>

    // ---- 最近一条 / 趋势 ----

    @Query("SELECT * FROM records WHERE deleted_at IS NULL AND type = :type ORDER BY occurred_at DESC LIMIT 1")
    fun observeLatestOfType(type: RecordType): Flow<RecordEntity?>

    @Query("SELECT * FROM records WHERE deleted_at IS NULL AND type = :type ORDER BY occurred_at DESC LIMIT 1")
    suspend fun latestOfType(type: RecordType): RecordEntity?

    /** 最近一条主粮/加餐记录，用于份数与克重的默认值兜底 */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND type = :type AND meal_kind = :kind " +
            "ORDER BY occurred_at DESC LIMIT 1",
    )
    suspend fun latestFoodOfKind(type: RecordType, kind: MealKind): RecordEntity?

    /** 体重曲线数据（按时间正序），UI 以"斤"展示 */
    @Query("SELECT * FROM records WHERE deleted_at IS NULL AND type = :type ORDER BY occurred_at ASC")
    fun observeAllOfType(type: RecordType): Flow<List<RecordEntity>>

    /** 喝水弹窗预填：最近一条喝水的 ml */
    @Query(
        "SELECT amount_ml FROM records WHERE deleted_at IS NULL AND type = :type AND amount_ml IS NOT NULL " +
            "ORDER BY occurred_at DESC LIMIT 1",
    )
    suspend fun getLastWaterAmount(type: RecordType): Int?

    // ---- 驱虫 / 疫苗 ----

    /** 内驱或外驱的最近一条，用于计算下次到期与倒计时 */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND type = :type AND deworm_kind = :kind " +
            "ORDER BY occurred_at DESC LIMIT 1",
    )
    fun observeLatestDeworm(type: RecordType, kind: DewormKind): Flow<RecordEntity?>

    /** 最近到期的疫苗记录（含下次接种日期，取最早到期的一条） */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND type = :type AND next_due_date IS NOT NULL " +
            "ORDER BY next_due_date ASC LIMIT 1",
    )
    fun observeNearestVaccineDue(type: RecordType): Flow<RecordEntity?>

    /** 提醒扫描：到期日在 [fromDay, toDay] 区间的驱虫/疫苗记录 */
    @Query(
        "SELECT * FROM records WHERE deleted_at IS NULL AND next_due_date IS NOT NULL " +
            "AND next_due_date BETWEEN :fromDay AND :toDay ORDER BY next_due_date ASC",
    )
    suspend fun getUpcomingDue(fromDay: Long, toDay: Long): List<RecordEntity>

    // ---- 备份/恢复 ----

    /** 备份导出专用：包含软删除墓碑，避免恢复后旧删除复活 */
    @Query("SELECT * FROM records ORDER BY id ASC")
    suspend fun getAll(): List<RecordEntity>

    @Query("SELECT COUNT(*) FROM records WHERE deleted_at IS NULL")
    suspend fun countActive(): Int

    /** 导入专用：携带显式 id 整体写入，须在 deleteAll 后调用 */
    @Insert
    suspend fun insertAll(records: List<RecordEntity>)

    @Query("DELETE FROM records")
    suspend fun deleteAll()
}
