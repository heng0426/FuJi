package com.xiaofu.daily.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xiaofu.daily.data.local.dao.AnomalyTagDao
import com.xiaofu.daily.data.local.dao.PhotoDao
import com.xiaofu.daily.data.local.dao.ProfileDao
import com.xiaofu.daily.data.local.dao.RecordDao
import com.xiaofu.daily.data.local.dao.SettingsDao
import com.xiaofu.daily.data.local.dao.SyncDao
import com.xiaofu.daily.data.local.entity.AnomalyTagEntity
import com.xiaofu.daily.data.local.entity.ProfileEntity
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.entity.RecordPhotoEntity
import com.xiaofu.daily.data.local.entity.SettingEntity
import com.xiaofu.daily.data.local.entity.SyncPeerEntity
import com.xiaofu.daily.data.local.entity.SyncStateEntity
import com.xiaofu.daily.sync.LegacySyncId
import com.xiaofu.daily.sync.SyncSettingsPolicy

@Database(
    entities = [
        RecordEntity::class,
        RecordPhotoEntity::class,
        ProfileEntity::class,
        AnomalyTagEntity::class,
        SettingEntity::class,
        SyncPeerEntity::class,
        SyncStateEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class XiaoFuDatabase : RoomDatabase() {

    abstract fun recordDao(): RecordDao
    abstract fun photoDao(): PhotoDao
    abstract fun profileDao(): ProfileDao
    abstract fun settingsDao(): SettingsDao
    abstract fun anomalyTagDao(): AnomalyTagDao
    abstract fun syncDao(): SyncDao

    companion object {
        const val DB_NAME = "xiaofu.db"

        private val PRESET_TAGS = listOf(
            "呕吐", "腹泻", "精神不佳", "食欲不振", "咳嗽", "外伤", "体温异常", "其他",
        )

        private val DEFAULT_SETTINGS = listOf(
            "serving_grams_current" to "15",
            "deworm_internal_cycle_days" to "90",
            "deworm_external_cycle_days" to "30",
            "notify_enabled" to "true",
            "notify_days_ahead" to "3",
            "notify_hour" to "9",
        )

        /** 迁入 v4 时用于区分“未改过的默认种子”和“用户实际修改过的同步设置” */
        private val SYNC_FACTORY_DEFAULTS = mapOf(
            "serving_grams_current" to "15",
            "deworm_internal_cycle_days" to "90",
            "deworm_external_cycle_days" to "30",
            "brush_cycle_days" to "2",
            "deworm_medicine_tags" to "[\"海乐妙\",\"大宠爱\",\"福来恩\",\"爱沃克\",\"博来恩\"]",
            "vaccine_name_tags" to "[\"猫三联\",\"狂犬疫苗\",\"妙三多\"]",
            "snack_type_tags" to "[\"冻干\",\"罐头\",\"猫条\",\"其他\"]",
        )

        /**
         * 首启种子数据（profile / 异常标签 / 默认设置 / sync_state）。
         * 种子 updated_at 一律为 0、local_seq 为 0，确保新装空手机首次同步绝不覆盖主力机真实数据。
         */
        val seedCallback: RoomDatabase.Callback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "INSERT INTO profile (id, name, created_at, updated_at, updated_by_device_id, local_seq) " +
                        "VALUES (1, '小福', 0, 0, '', 0)",
                )
                PRESET_TAGS.forEachIndexed { index, tag ->
                    db.execSQL(
                        "INSERT INTO anomaly_tags (name, is_preset, sort_order, updated_at, updated_by_device_id, local_seq) " +
                            "VALUES (?, ?, ?, 0, '', 0)",
                        arrayOf<Any?>(tag, 1, index),
                    )
                }
                DEFAULT_SETTINGS.forEach { (key, value) ->
                    db.execSQL(
                        "INSERT INTO settings (`key`, value, updated_at, updated_by_device_id, local_seq) " +
                            "VALUES (?, ?, 0, '', 0)",
                        arrayOf<Any?>(key, value),
                    )
                }
                db.execSQL("INSERT OR IGNORE INTO sync_state (id, local_seq) VALUES (1, 0)")
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                // 份数只保留整份：历史 0.5 等小数值四舍五入（0.5 → 1），并夹取到 1–20。
                // 列类型仍为 REAL（schema v1），不因数据归一触发结构迁移。
                db.execSQL(
                    "UPDATE records SET serving_count = MAX(1, MIN(20, CAST(ROUND(serving_count) AS INTEGER))) " +
                        "WHERE type = 'FOOD' AND serving_count IS NOT NULL " +
                        "AND (serving_count < 1 OR serving_count > 20 " +
                        "OR serving_count != CAST(serving_count AS INTEGER))",
                )
            }
        }

        fun build(context: Context): XiaoFuDatabase =
            Room.databaseBuilder(context.applicationContext, XiaoFuDatabase::class.java, DB_NAME)
                .addCallback(seedCallback)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()

        /** v2：新增就医记录字段（全部可空，不影响既有记录） */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN vet_hospital TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN vet_doctor TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN vet_diagnosis TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN vet_cost_yuan INTEGER")
            }
        }

        /** v3：刷牙记录补充配合度、牙膏用品、口腔状态（全部可空，旧记录保持原样） */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN brush_cooperation INTEGER")
                db.execSQL("ALTER TABLE records ADD COLUMN brush_toothpaste TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN brush_mouth_status TEXT")
            }
        }

        /** v4：局域网多机同步字段、软删除墓碑、确定性历史指纹去重与同步元表 */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                var seq = 0L

                // 1. records 表新增同步列
                db.execSQL("ALTER TABLE records ADD COLUMN sync_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE records ADD COLUMN deleted_at INTEGER")
                db.execSQL("ALTER TABLE records ADD COLUMN source_device_id TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN source_device_name TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN updated_by_device_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE records ADD COLUMN local_seq INTEGER NOT NULL DEFAULT 0")

                // 按 id 升序读取所有存量记录，计算确定性指纹 UUID 并赋初始 local_seq
                val rowIds = ArrayList<Long>()
                val fieldItems = ArrayList<LegacySyncId.Fields>()
                db.query(
                    "SELECT id, type, occurred_at, created_at, amount_ml, meal_kind, serving_count, " +
                        "grams_per_serving, total_grams, snack_type, weight_grams, deworm_kind, " +
                        "medicine, next_due_date, vaccine_name, anomaly_category, severity, " +
                        "vet_hospital, vet_doctor, vet_diagnosis, vet_cost_yuan, " +
                        "brush_cooperation, brush_toothpaste, brush_mouth_status, note " +
                        "FROM records ORDER BY id ASC",
                ).use { c ->
                    while (c.moveToNext()) {
                        rowIds += c.getLong(0)
                        fieldItems += LegacySyncId.Fields(
                            type = c.getString(1),
                            occurredAt = c.getLong(2),
                            createdAt = c.getLong(3),
                            amountMl = if (c.isNull(4)) null else c.getInt(4),
                            mealKind = if (c.isNull(5)) null else c.getString(5),
                            servingCount = if (c.isNull(6)) null else c.getDouble(6),
                            gramsPerServing = if (c.isNull(7)) null else c.getInt(7),
                            totalGrams = if (c.isNull(8)) null else c.getInt(8),
                            snackType = if (c.isNull(9)) null else c.getString(9),
                            weightGrams = if (c.isNull(10)) null else c.getInt(10),
                            dewormKind = if (c.isNull(11)) null else c.getString(11),
                            medicine = if (c.isNull(12)) null else c.getString(12),
                            nextDueDate = if (c.isNull(13)) null else c.getLong(13),
                            vaccineName = if (c.isNull(14)) null else c.getString(14),
                            anomalyCategory = if (c.isNull(15)) null else c.getString(15),
                            severity = if (c.isNull(16)) null else c.getString(16),
                            vetHospital = if (c.isNull(17)) null else c.getString(17),
                            vetDoctor = if (c.isNull(18)) null else c.getString(18),
                            vetDiagnosis = if (c.isNull(19)) null else c.getString(19),
                            vetCostYuan = if (c.isNull(20)) null else c.getInt(20),
                            brushCooperation = if (c.isNull(21)) null else c.getInt(21),
                            brushToothpaste = if (c.isNull(22)) null else c.getString(22),
                            brushMouthStatus = if (c.isNull(23)) null else c.getString(23),
                            note = if (c.isNull(24)) null else c.getString(24),
                        )
                    }
                }
                val syncIds = LegacySyncId.assignBatch(fieldItems)
                rowIds.forEachIndexed { idx, id ->
                    seq += 1L
                    db.execSQL(
                        "UPDATE records SET sync_id = ?, local_seq = ? WHERE id = ?",
                        arrayOf<Any?>(syncIds[idx], seq, id),
                    )
                }

                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_records_sync_id` ON `records` (`sync_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_records_local_seq` ON `records` (`local_seq`)")

                // 2. profile 表新增同步列；若仍是未改过的初始默认档案，updated_at 归零防覆盖主力机
                db.execSQL("ALTER TABLE profile ADD COLUMN updated_by_device_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE profile ADD COLUMN local_seq INTEGER NOT NULL DEFAULT 0")
                var profileEdited = false
                db.query(
                    "SELECT name, birthday_day, breed, gender, photo_file, created_at, updated_at FROM profile WHERE id = 1",
                ).use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        val untouched = name == "小福" &&
                            c.isNull(1) && c.isNull(2) && c.isNull(3) && c.isNull(4) &&
                            c.getLong(5) == c.getLong(6)
                        profileEdited = !untouched
                    }
                }
                if (profileEdited) {
                    seq += 1L
                    db.execSQL("UPDATE profile SET local_seq = ? WHERE id = 1", arrayOf<Any?>(seq))
                } else {
                    db.execSQL("UPDATE profile SET updated_at = 0, local_seq = 0 WHERE id = 1")
                }

                // 3. anomaly_tags 表新增同步列与软删除；已有自定义标签赋初始时间戳与序号
                db.execSQL("ALTER TABLE anomaly_tags ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE anomaly_tags ADD COLUMN deleted_at INTEGER")
                db.execSQL("ALTER TABLE anomaly_tags ADD COLUMN updated_by_device_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE anomaly_tags ADD COLUMN local_seq INTEGER NOT NULL DEFAULT 0")
                val customTagIds = ArrayList<Long>()
                db.query("SELECT id FROM anomaly_tags WHERE is_preset = 0 ORDER BY id ASC").use { c ->
                    while (c.moveToNext()) customTagIds += c.getLong(0)
                }
                customTagIds.forEach { tagId ->
                    seq += 1L
                    db.execSQL(
                        "UPDATE anomaly_tags SET updated_at = ?, local_seq = ? WHERE id = ?",
                        arrayOf<Any?>(now - 1_000L, seq, tagId),
                    )
                }

                // 4. settings 表新增同步列；非出厂默认值的同步键赋初始时间戳与序号
                db.execSQL("ALTER TABLE settings ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE settings ADD COLUMN updated_by_device_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE settings ADD COLUMN local_seq INTEGER NOT NULL DEFAULT 0")
                val syncedKeysToStamp = ArrayList<String>()
                db.query("SELECT `key`, value FROM settings").use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        val value = c.getString(1)
                        if (SyncSettingsPolicy.isSynced(key) && SYNC_FACTORY_DEFAULTS[key] != value) {
                            syncedKeysToStamp += key
                        }
                    }
                }
                syncedKeysToStamp.forEach { key ->
                    seq += 1L
                    db.execSQL(
                        "UPDATE settings SET updated_at = ?, local_seq = ? WHERE `key` = ?",
                        arrayOf<Any?>(now - 1_000L, seq, key),
                    )
                }

                // 5. 新增同步元表
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_peers` (" +
                        "`device_id` TEXT NOT NULL, " +
                        "`device_name` TEXT NOT NULL, " +
                        "`shared_secret_b64` TEXT NOT NULL, " +
                        "`last_ip` TEXT, " +
                        "`last_port` INTEGER NOT NULL DEFAULT 45679, " +
                        "`last_remote_seq` INTEGER NOT NULL DEFAULT 0, " +
                        "`last_synced_at` INTEGER NOT NULL DEFAULT 0, " +
                        "`paired_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`device_id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_state` (" +
                        "`id` INTEGER NOT NULL, " +
                        "`local_seq` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_state (id, local_seq) VALUES (1, ?)",
                    arrayOf<Any?>(seq),
                )
            }
        }

        /** v5：碎碎念新增标签快照列（可空，不影响既有记录） */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN moment_tags TEXT")
            }
        }
    }
}
