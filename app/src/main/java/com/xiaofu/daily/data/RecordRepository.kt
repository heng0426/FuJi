package com.xiaofu.daily.data

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.xiaofu.daily.data.local.XiaoFuDatabase
import com.xiaofu.daily.data.local.entity.AnomalyTagEntity
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.entity.RecordPhotoEntity
import com.xiaofu.daily.data.local.entity.SettingEntity
import com.xiaofu.daily.data.local.model.BrushCooperationLabels
import com.xiaofu.daily.data.local.model.DewormKind
import com.xiaofu.daily.data.local.model.MealKind
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.data.local.model.Severity
import com.xiaofu.daily.widget.WidgetUpdater
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** 当日概览：喝水合计、主粮/加餐份数与克数、体重 */
data class DaySummary(
    val waterMl: Int = 0,
    val waterCount: Int = 0,
    val mainServings: Int = 0,
    val mainGrams: Int = 0,
    val snackServings: Int = 0,
    val snackGrams: Int = 0,
    val weightGrams: Int? = null,
) {
    val hasFood: Boolean get() = mainServings > 0 || snackServings > 0
}

/** 首页到期提醒（T-3 内出现，含已超期） */
data class DueInfo(
    val label: String,
    val daysLeft: Long,
    val type: RecordType,
) {
    val text: String
        get() = when {
            daysLeft == 0L -> "${label}今天到期"
            daysLeft > 0 -> "${label}还有 $daysLeft 天到期"
            else -> "${label}已超期 ${-daysLeft} 天"
        }
}

/** 记录页的到期卡：内驱 / 外驱 / 疫苗 */
data class DueCard(
    val title: String,
    val dueDay: Long,
    val daysLeft: Long,
    val type: RecordType,
    val note: String?,
    /** 产生这个到期日的驱虫/疫苗记录 */
    val recordId: Long,
) {
    val daysText: String
        get() = if (daysLeft >= 0) "还有 $daysLeft 天" else "已超期 ${-daysLeft} 天"
}

/**
 * 刷牙状态：由「最近一次刷牙」与「周期天数」推导。
 *
 * daysSince 以本地日期差计算（今天刷过 = 0），不受时刻影响；
 * lastAt 为空表示从未记录。
 */
data class BrushStatus(
    val lastAt: Long?,
    val daysSince: Long?,
    val cycleDays: Int,
) {
    /** 达到或超过周期，该刷牙了 */
    val isDue: Boolean get() = daysSince != null && daysSince >= cycleDays

    /** 距离下次到期还有几天；已到期或未记录为 0 */
    val daysUntilDue: Long
        get() = when {
            daysSince == null -> 0
            else -> (cycleDays - daysSince).coerceAtLeast(0)
        }
}

/** 删除快照：用于 Snackbar 撤销（照片文件保留，仅回写数据库行） */
data class RecordSnapshot(
    val record: RecordEntity,
    val photos: List<RecordPhotoEntity>,
)

object SettingsKeys {
    const val SERVING_GRAMS = "serving_grams_current"
    const val LAST_SERVINGS = "last_servings"
    const val SNACK_GRAMS = "snack_grams_current"
    const val SNACK_SERVINGS = "snack_servings_current"
    const val SNACK_GRAMS_BY_TYPE_PREFIX = "snack_grams_by_type:"
    const val SNACK_SERVINGS_BY_TYPE_PREFIX = "snack_servings_by_type:"

    fun snackGramsKey(type: String): String = SNACK_GRAMS_BY_TYPE_PREFIX + type
    fun snackServingsKey(type: String): String = SNACK_SERVINGS_BY_TYPE_PREFIX + type
    const val LAST_WEIGHT_GRAMS = "last_weight_grams"
    const val FOOD_PRESETS = "food_presets"
    const val TYPE_ORDER = "record_type_order"
    const val DEWORM_INTERNAL_DAYS = "deworm_internal_cycle_days"
    const val DEWORM_EXTERNAL_DAYS = "deworm_external_cycle_days"
    const val NOTIFY_ENABLED = "notify_enabled"
    const val NOTIFY_DAYS_AHEAD = "notify_days_ahead"
    const val NOTIFY_HOUR = "notify_hour"
    const val LAST_WATER_ML = "last_water_ml"
    const val LAST_SNACK_TYPE = "last_snack_type"
    const val NOTIFY_LAST_DAY = "notify_last_day"
    const val DEWORM_MEDICINE_TAGS = "deworm_medicine_tags"
    const val VACCINE_NAME_TAGS = "vaccine_name_tags"
    const val SNACK_TYPE_TAGS = "snack_type_tags"

    // ---- 口腔刷牙 ----
    const val BRUSH_CYCLE_DAYS = "brush_cycle_days"
    const val BRUSH_REMIND_ENABLED = "brush_remind_enabled"
    const val BRUSH_REMIND_HOUR = "brush_remind_hour"
    const val BRUSH_NOTIFY_LAST_DAY = "brush_notify_last_day"
}

/** 药品名/疫苗名称/加餐类型 的常用标签默认值；存 settings 表后可增删（含默认项），随备份导出/导入同步 */
private val DefaultNameTags = mapOf(
    SettingsKeys.DEWORM_MEDICINE_TAGS to listOf("海乐妙", "大宠爱", "福来恩", "爱沃克", "博来恩"),
    SettingsKeys.VACCINE_NAME_TAGS to listOf("猫三联", "狂犬疫苗", "妙三多"),
    SettingsKeys.SNACK_TYPE_TAGS to listOf("冻干", "罐头", "猫条", "其他"),
)

/** 从 settings 行解析各加餐分类的记忆值：份数 1–20、克重 1–200，两项齐全才生效 */
internal fun parseSnackMemories(rows: List<SettingEntity>): Map<String, SnackDefaults> {
    val servings = mutableMapOf<String, Int>()
    val grams = mutableMapOf<String, Int>()
    rows.forEach { row ->
        when {
            row.key.startsWith(SettingsKeys.SNACK_SERVINGS_BY_TYPE_PREFIX) -> {
                val type = row.key.removePrefix(SettingsKeys.SNACK_SERVINGS_BY_TYPE_PREFIX)
                val value = row.value.toDoubleOrNull()?.roundToInt()?.coerceIn(1, 20)
                if (type.isNotBlank() && value != null) servings[type] = value
            }

            row.key.startsWith(SettingsKeys.SNACK_GRAMS_BY_TYPE_PREFIX) -> {
                val type = row.key.removePrefix(SettingsKeys.SNACK_GRAMS_BY_TYPE_PREFIX)
                val value = row.value.toIntOrNull()?.coerceIn(1, 200)
                if (type.isNotBlank() && value != null) grams[type] = value
            }
        }
    }
    return servings.mapNotNull { (type, count) -> grams[type]?.let { type to SnackDefaults(count, it) } }.toMap()
}

@OptIn(ExperimentalCoroutinesApi::class)
/** 照片墙条目：异常记录 + 磁盘文件 */
data class AnomalyPhotoItem(val record: RecordEntity, val file: File)

class RecordRepository(
    db: XiaoFuDatabase,
    context: Context,
) {
    private val recordDao = db.recordDao()
    private val photoDao = db.photoDao()
    private val profileDao = db.profileDao()
    private val settingsDao = db.settingsDao()
    private val tagDao = db.anomalyTagDao()
    private val photoStore = PhotoStore(context.applicationContext)
    private val appContext = context.applicationContext

    /** 记录/档案变化后通知桌面小组件（合并短时间内的多次请求） */
    private fun requestWidgetRefresh() = WidgetUpdater.refreshAllAsync(appContext)

    // ---------- 查询 ----------

    fun observeTimeline(limit: Int): Flow<List<RecordEntity>> =
        recordDao.observeTimelinePage(Long.MAX_VALUE, Long.MAX_VALUE, limit)

    fun observeRange(startMs: Long, endMs: Long): Flow<List<RecordEntity>> =
        recordDao.observeByRange(startMs, endMs)

    /** 近 N 天（含今天）的记录与"今天"日期；跨零点自动换窗口 */
    fun observeRecentDays(days: Int): Flow<Pair<LocalDate, List<RecordEntity>>> =
        observeToday().flatMapLatest { today ->
            val zone = ZoneId.systemDefault()
            val start = today.minusDays((days - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            recordDao.observeByRange(start, end).map { today to it }
        }

    fun observeByType(type: RecordType, limit: Int = 300): Flow<List<RecordEntity>> =
        recordDao.observeByType(type, limit)

    /**
     * 当前本地日期：跨零点自动发射新值，驱动"今日"汇总与到期天数重建。
     * 用 delay 精确等到下一个零点，空闲时不做轮询。
     */
    private fun observeToday(): Flow<LocalDate> = flow {
        while (true) {
            // 每轮重新取时区，用户改时区后下一次零点切换即可生效
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            emit(today)
            val nextMidnight = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            delay((nextMidnight - System.currentTimeMillis()).coerceAtLeast(1_000L))
        }
    }.distinctUntilChanged()

    /** 提醒提前天数：首页到期条与通知使用同一设置 */
    private fun observeNotifyDaysAhead(): Flow<Long> =
        settingsDao.observeAll()
            .map { rows ->
                rows.firstOrNull { it.key == SettingsKeys.NOTIFY_DAYS_AHEAD }?.value?.toLongOrNull()
                    ?: NOTIFY_DAYS_AHEAD
            }
            .distinctUntilChanged()

    /** 记录页顶部到期卡：内驱、外驱、疫苗各自最近一条的到期日 */
    fun observeDueCards(): Flow<List<DueCard>> =
        observeToday().flatMapLatest { today ->
            val todayDay = today.toEpochDay()
            combine(
                recordDao.observeLatestDeworm(RecordType.DEWORM, DewormKind.INTERNAL),
                recordDao.observeLatestDeworm(RecordType.DEWORM, DewormKind.EXTERNAL),
                recordDao.observeNearestVaccineDue(RecordType.VACCINE),
            ) { internal, external, vaccine ->
                buildList {
                    internal?.nextDueDate?.let {
                        add(DueCard("内驱", it, it - todayDay, RecordType.DEWORM, internal.medicine, internal.id))
                    }
                    external?.nextDueDate?.let {
                        add(DueCard("外驱", it, it - todayDay, RecordType.DEWORM, external.medicine, external.id))
                    }
                    vaccine?.nextDueDate?.let {
                        add(DueCard("疫苗", it, it - todayDay, RecordType.VACCINE, vaccine.vaccineName, vaccine.id))
                    }
                }.sortedBy { it.dueDay }
            }
        }

    // ---------- 口腔刷牙 ----------

    /** 刷牙周期（天）：默认 2 天，对应牙结石护理建议的 2–3 天一次 */
    fun observeBrushCycleDays(): Flow<Int> =
        settingsDao.observeAll()
            .map { rows ->
                rows.firstOrNull { it.key == SettingsKeys.BRUSH_CYCLE_DAYS }
                    ?.value?.toIntOrNull()?.coerceIn(MIN_BRUSH_CYCLE, MAX_BRUSH_CYCLE)
                    ?: DEFAULT_BRUSH_CYCLE
            }
            .distinctUntilChanged()

    /** 刷牙提醒开关（默认开） */
    fun observeBrushRemindEnabled(): Flow<Boolean> =
        settingsDao.observeAll()
            .map { rows ->
                rows.firstOrNull { it.key == SettingsKeys.BRUSH_REMIND_ENABLED }?.value != "false"
            }
            .distinctUntilChanged()

    fun observeLatestBrush(): Flow<RecordEntity?> = recordDao.observeLatestOfType(RecordType.BRUSH)

    fun observeBrushRecords(): Flow<List<RecordEntity>> = recordDao.observeAllOfType(RecordType.BRUSH)

    fun observeBrushStatus(): Flow<BrushStatus> =
        combine(observeToday(), observeLatestBrush(), observeBrushCycleDays()) { today, latest, cycle ->
            val days = latest?.occurredAt?.toLocalDate()?.let { ChronoUnit.DAYS.between(it, today) }
            BrushStatus(lastAt = latest?.occurredAt, daysSince = days, cycleDays = cycle)
        }

    /** 提醒扫描用的一次性读取 */
    suspend fun brushStatus(): BrushStatus {
        val cycle = settingsDao.get(SettingsKeys.BRUSH_CYCLE_DAYS)?.toIntOrNull()
            ?.coerceIn(MIN_BRUSH_CYCLE, MAX_BRUSH_CYCLE) ?: DEFAULT_BRUSH_CYCLE
        val latest = recordDao.latestOfType(RecordType.BRUSH)
        val days = latest?.occurredAt?.let {
            ChronoUnit.DAYS.between(it.toLocalDate(), LocalDate.now(ZoneId.systemDefault()))
        }
        return BrushStatus(latest?.occurredAt, days, cycle)
    }

    suspend fun brushCycleDays(): Int =
        settingsDao.get(SettingsKeys.BRUSH_CYCLE_DAYS)?.toIntOrNull()
            ?.coerceIn(MIN_BRUSH_CYCLE, MAX_BRUSH_CYCLE) ?: DEFAULT_BRUSH_CYCLE

    suspend fun setBrushCycleDays(days: Int) {
        putSetting(SettingsKeys.BRUSH_CYCLE_DAYS, days.coerceIn(MIN_BRUSH_CYCLE, MAX_BRUSH_CYCLE).toString())
    }

    suspend fun brushRemindEnabled(): Boolean =
        settingsDao.get(SettingsKeys.BRUSH_REMIND_ENABLED) != "false"

    suspend fun setBrushRemindEnabled(enabled: Boolean) {
        putSetting(SettingsKeys.BRUSH_REMIND_ENABLED, enabled.toString())
    }

    suspend fun brushRemindHour(): Int =
        settingsDao.get(SettingsKeys.BRUSH_REMIND_HOUR)?.toIntOrNull()?.coerceIn(0, 23)
            ?: DEFAULT_BRUSH_REMIND_HOUR

    suspend fun setBrushRemindHour(hour: Int) {
        putSetting(SettingsKeys.BRUSH_REMIND_HOUR, hour.coerceIn(0, 23).toString())
    }

    /** 刷牙记录：写时间、配合度、牙膏/口腔状态、备注与照片，复用通用照片表 */
    suspend fun saveBrush(
        note: String?,
        occurredAt: Long,
        newPhotoUris: List<Uri>,
        existing: RecordEntity? = null,
        keepPhotoNames: List<String> = emptyList(),
        cooperation: Int? = null,
        toothpaste: String? = null,
        mouthStatus: String? = null,
    ): Long {
        val record = (existing ?: base(RecordType.BRUSH, occurredAt)).copy(
            occurredAt = occurredAt,
            note = note,
            brushCooperation = cooperation?.coerceIn(1, BrushCooperationLabels.size),
            brushToothpaste = toothpaste?.takeIf { it.isNotBlank() },
            brushMouthStatus = mouthStatus?.takeIf { it.isNotBlank() },
            updatedAt = now(),
        )
        val id = if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            existing.id
        }
        val names = keepPhotoNames + newPhotoUris.mapNotNull { photoStore.import(it) }
        photoDao.deleteByRecordId(id)
        if (names.isNotEmpty()) {
            photoDao.insertAll(
                names.mapIndexed { index, name ->
                    RecordPhotoEntity(recordId = id, fileName = name, sortOrder = index)
                },
            )
        }
        requestWidgetRefresh()
        return id
    }

    fun observeDaySummary(): Flow<DaySummary> =
        observeToday().flatMapLatest { today ->
            val zone = ZoneId.systemDefault()
            val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

            val water = recordDao.observeDayWaterMl(RecordType.WATER, start, end)
            val waterCount = recordDao.observeDayWaterCount(RecordType.WATER, start, end)
            val food = recordDao.observeDayFoodSummary(RecordType.FOOD, start, end)
            val weight = recordDao.observeLatestOfType(RecordType.WEIGHT)

            combine(water, waterCount, food, weight) { waterMl, count, foodRows, latestWeight ->
                val main = foodRows.firstOrNull { it.mealKind == MealKind.MAIN }
                val snack = foodRows.firstOrNull { it.mealKind == MealKind.SNACK }
                DaySummary(
                    waterMl = waterMl,
                    waterCount = count,
                    mainServings = main?.servings?.roundToInt() ?: 0,
                    mainGrams = main?.grams ?: 0,
                    snackServings = snack?.servings?.roundToInt() ?: 0,
                    snackGrams = snack?.grams ?: 0,
                    weightGrams = latestWeight?.weightGrams,
                )
            }
        }

    fun observeDueSoon(): Flow<DueInfo?> =
        combine(observeToday(), observeNotifyDaysAhead()) { today, daysAhead -> today to daysAhead }
            .flatMapLatest { (today, daysAhead) ->
                combine(
                    recordDao.observeLatestDeworm(RecordType.DEWORM, DewormKind.INTERNAL),
                    recordDao.observeLatestDeworm(RecordType.DEWORM, DewormKind.EXTERNAL),
                    recordDao.observeNearestVaccineDue(RecordType.VACCINE),
                ) { i, e, v ->
                    val candidates = buildList {
                        i?.nextDueDate?.let { add(Triple("内驱", it, RecordType.DEWORM)) }
                        e?.nextDueDate?.let { add(Triple("外驱", it, RecordType.DEWORM)) }
                        v?.nextDueDate?.let { add(Triple("疫苗", it, RecordType.VACCINE)) }
                    }
                    candidates.minByOrNull { it.second }?.let { (label, dueDay, type) ->
                        val daysLeft = dueDay - today.toEpochDay()
                        if (daysLeft <= daysAhead) DueInfo(label, daysLeft, type) else null
                    }
                }
            }

    fun observeServingGrams(): Flow<Int> =
        settingsDao.observeAll().map { rows ->
            rows.firstOrNull { it.key == SettingsKeys.SERVING_GRAMS }?.value?.toIntOrNull() ?: 15
        }

    fun observeTags(): Flow<List<AnomalyTagEntity>> = tagDao.observeAll()

    fun observeProfile(): Flow<com.xiaofu.daily.data.local.entity.ProfileEntity?> = profileDao.observeProfile()

    suspend fun updateProfile(profile: com.xiaofu.daily.data.local.entity.ProfileEntity) {
        profileDao.upsert(profile.copy(updatedAt = System.currentTimeMillis()))
        requestWidgetRefresh()
    }

    fun observeSettings(): Flow<List<SettingEntity>> = settingsDao.observeAll()

    suspend fun lastWaterMl(): Int =
        settingsDao.get(SettingsKeys.LAST_WATER_ML)?.toIntOrNull()
            ?: recordDao.getLastWaterAmount(RecordType.WATER)
            ?: 50

    suspend fun lastSnackType(): String? = settingsDao.get(SettingsKeys.LAST_SNACK_TYPE)

    /** 每个加餐分类独立记忆的份数与克重；key 为分类名（与 snack_type_tags 一致） */
    suspend fun snackMemories(): Map<String, SnackDefaults> = parseSnackMemories(settingsDao.getAll())

    suspend fun lastServings(kind: MealKind = MealKind.MAIN): Int {
        val key = if (kind == MealKind.SNACK) SettingsKeys.SNACK_SERVINGS else SettingsKeys.LAST_SERVINGS
        return settingsDao.get(key)?.toDoubleOrNull()?.roundToInt()?.coerceIn(1, 20)
            ?: recordDao.latestFoodOfKind(RecordType.FOOD, kind)?.servingCount?.roundToInt()?.coerceIn(1, 20)
            ?: 1
    }

    suspend fun lastWeightGrams(): Int? =
        settingsDao.get(SettingsKeys.LAST_WEIGHT_GRAMS)?.toIntOrNull()
            ?: recordDao.latestOfType(RecordType.WEIGHT)?.weightGrams

    suspend fun foodPresets(): List<FoodPreset> {
        val raw = settingsDao.get(SettingsKeys.FOOD_PRESETS)
        val custom = runCatching {
            val array = org.json.JSONArray(raw ?: "[]")
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val servings = item.optInt("servings", 1).coerceIn(1, 20)
                FoodPreset(name, servings)
            }
        }.getOrDefault(emptyList())
        return FoodPreset.defaults + custom.filter { candidate -> FoodPreset.defaults.none { it.name == candidate.name } }
    }

    suspend fun addFoodPreset(name: String, servings: Int) {
        val clean = name.trim().take(8)
        if (clean.isBlank()) return
        val custom = customPresets().filterNot { it.name == clean } +
            FoodPreset(clean, servings.coerceIn(1, 20))
        saveCustomPresets(custom)
    }

    suspend fun deleteFoodPreset(name: String) {
        saveCustomPresets(customPresets().filterNot { it.name == name })
    }

    private suspend fun customPresets(): List<FoodPreset> =
        foodPresets().filter { candidate -> FoodPreset.defaults.none { it.name == candidate.name } }

    private suspend fun saveCustomPresets(custom: List<FoodPreset>) {
        val array = org.json.JSONArray()
        custom.forEach {
            array.put(org.json.JSONObject().put("name", it.name).put("servings", it.servings))
        }
        settingsDao.put(SettingEntity(SettingsKeys.FOOD_PRESETS, array.toString()))
    }

    suspend fun setting(key: String): String? = settingsDao.get(key)

    suspend fun putSetting(key: String, value: String) = settingsDao.put(SettingEntity(key, value))

    suspend fun servingGrams(kind: MealKind = MealKind.MAIN): Int {
        val key = if (kind == MealKind.SNACK) SettingsKeys.SNACK_GRAMS else SettingsKeys.SERVING_GRAMS
        return settingsDao.get(key)?.toIntOrNull()
            ?: recordDao.latestFoodOfKind(RecordType.FOOD, kind)?.gramsPerServing
            ?: 15
    }

    suspend fun dewormCycleDays(kind: DewormKind): Int {
        val key = if (kind == DewormKind.INTERNAL) SettingsKeys.DEWORM_INTERNAL_DAYS else SettingsKeys.DEWORM_EXTERNAL_DAYS
        return settingsDao.get(key)?.toIntOrNull() ?: if (kind == DewormKind.INTERNAL) 90 else 30
    }

    // ---------- 药品名 / 疫苗名称 常用标签 ----------

    /** 首次读取时写入默认值落库，使删除默认标签可持久化 */
    suspend fun nameTags(key: String): List<String> {
        val raw = settingsDao.get(key) ?: run {
            val initial = DefaultNameTags[key].orEmpty()
            saveNameTags(key, initial)
            return initial
        }
        return parseNameTags(raw) ?: DefaultNameTags[key].orEmpty()
    }

    suspend fun addNameTag(key: String, name: String) {
        val clean = name.trim().take(20)
        if (clean.isBlank()) return
        saveNameTags(key, nameTags(key).filterNot { it == clean } + clean)
    }

    suspend fun removeNameTag(key: String, name: String) {
        saveNameTags(key, nameTags(key).filterNot { it == name })
    }

    private fun parseNameTags(raw: String): List<String>? = runCatching {
        val array = org.json.JSONArray(raw)
        (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf { it.isNotBlank() } }
    }.getOrNull()

    private suspend fun saveNameTags(key: String, tags: List<String>) {
        val array = org.json.JSONArray()
        tags.forEach { array.put(it) }
        settingsDao.put(SettingEntity(key, array.toString()))
    }

    // ---------- 写入 ----------

    private fun now(): Long = System.currentTimeMillis()

    private fun base(type: RecordType, occurredAt: Long, note: String? = null) = RecordEntity(
        type = type,
        occurredAt = occurredAt,
        note = note,
        createdAt = now(),
        updatedAt = now(),
    )

    suspend fun saveWater(
        ml: Int,
        occurredAt: Long,
        existing: RecordEntity? = null,
        note: String? = null,
    ): Long {
        settingsDao.put(SettingEntity(SettingsKeys.LAST_WATER_ML, ml.toString()))
        val cleanNote = note?.trim()?.ifBlank { null }
        val id = if (existing == null) {
            recordDao.insert(base(RecordType.WATER, occurredAt, cleanNote).copy(amountMl = ml))
        } else {
            recordDao.update(
                existing.copy(amountMl = ml, occurredAt = occurredAt, note = cleanNote, updatedAt = now()),
            )
            existing.id
        }
        requestWidgetRefresh()
        return id
    }

    suspend fun saveFood(
        mealKind: MealKind,
        servings: Int,
        gramsPerServing: Int,
        snackType: String?,
        occurredAt: Long,
        existing: RecordEntity? = null,
        rememberDefaults: Boolean = true,
        note: String? = null,
    ): Long {
        // 只允许整份 1–20；历史半份由 DB 打开时归一，不再写入小数
        val wholeServings = servings.coerceIn(1, 20)
        val grams = gramsPerServing.coerceIn(1, 200)
        val total = wholeServings * grams
        if (rememberDefaults) {
            val gramsKey = if (mealKind == MealKind.SNACK) SettingsKeys.SNACK_GRAMS else SettingsKeys.SERVING_GRAMS
            val servingsKey = if (mealKind == MealKind.SNACK) SettingsKeys.SNACK_SERVINGS else SettingsKeys.LAST_SERVINGS
            settingsDao.put(SettingEntity(gramsKey, grams.toString()))
            settingsDao.put(SettingEntity(servingsKey, wholeServings.toString()))
        }
        if (mealKind == MealKind.SNACK && !snackType.isNullOrBlank()) {
            settingsDao.put(SettingEntity(SettingsKeys.LAST_SNACK_TYPE, snackType))
            settingsDao.put(SettingEntity(SettingsKeys.snackServingsKey(snackType), wholeServings.toString()))
            settingsDao.put(SettingEntity(SettingsKeys.snackGramsKey(snackType), grams.toString()))
        }
        val record = (existing ?: base(RecordType.FOOD, occurredAt)).copy(
            occurredAt = occurredAt,
            mealKind = mealKind,
            servingCount = wholeServings.toDouble(),
            gramsPerServing = grams,
            totalGrams = total,
            snackType = if (mealKind == MealKind.SNACK) snackType else null,
            note = note?.trim()?.ifBlank { null },
            updatedAt = now(),
        )
        val id = if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            record.id
        }
        requestWidgetRefresh()
        return id
    }

    suspend fun saveWeight(grams: Int, occurredAt: Long, note: String?, existing: RecordEntity? = null): Long {
        settingsDao.put(SettingEntity(SettingsKeys.LAST_WEIGHT_GRAMS, grams.toString()))
        val record = (existing ?: base(RecordType.WEIGHT, occurredAt)).copy(
            occurredAt = occurredAt,
            weightGrams = grams,
            note = note,
            updatedAt = now(),
        )
        return if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            record.id
        }
    }

    suspend fun saveDeworm(
        kind: DewormKind,
        medicine: String?,
        nextDueDay: Long?,
        occurredAt: Long,
        note: String?,
        existing: RecordEntity? = null,
    ): Long {
        val due = nextDueDay ?: (occurredAt.toLocalDate().toEpochDay() + dewormCycleDays(kind))
        val record = (existing ?: base(RecordType.DEWORM, occurredAt)).copy(
            occurredAt = occurredAt,
            dewormKind = kind,
            medicine = medicine,
            nextDueDate = due,
            note = note,
            updatedAt = now(),
        )
        return if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            record.id
        }
    }

    suspend fun saveVaccine(
        name: String,
        nextDueDay: Long?,
        occurredAt: Long,
        note: String?,
        existing: RecordEntity? = null,
    ): Long {
        val record = (existing ?: base(RecordType.VACCINE, occurredAt)).copy(
            occurredAt = occurredAt,
            vaccineName = name,
            nextDueDate = nextDueDay,
            note = note,
            updatedAt = now(),
        )
        return if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            record.id
        }
    }

    suspend fun saveAnomaly(
        category: String,
        severity: Severity?,
        note: String?,
        occurredAt: Long,
        newPhotoUris: List<Uri>,
        existing: RecordEntity? = null,
        keepPhotoNames: List<String> = emptyList(),
    ): Long {
        val record = (existing ?: base(RecordType.ANOMALY, occurredAt)).copy(
            occurredAt = occurredAt,
            anomalyCategory = category,
            severity = severity,
            note = note,
            updatedAt = now(),
        )
        val id = if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            existing.id
        }
        val names = keepPhotoNames + newPhotoUris.mapNotNull { photoStore.import(it) }
        photoDao.deleteByRecordId(id)
        if (names.isNotEmpty()) {
            photoDao.insertAll(names.mapIndexed { index, name ->
                RecordPhotoEntity(recordId = id, fileName = name, sortOrder = index)
            })
        }
        return id
    }

    /** 就医记录：医院/医生/诊断/费用选填，照片与异常共用照片表 */
    suspend fun saveVet(
        hospital: String?,
        doctor: String?,
        diagnosis: String?,
        costYuan: Int?,
        note: String?,
        occurredAt: Long,
        newPhotoUris: List<Uri> = emptyList(),
        existing: RecordEntity? = null,
        keepPhotoNames: List<String> = emptyList(),
    ): Long {
        val record = (existing ?: base(RecordType.VET, occurredAt)).copy(
            occurredAt = occurredAt,
            vetHospital = hospital?.trim()?.ifBlank { null },
            vetDoctor = doctor?.trim()?.ifBlank { null },
            vetDiagnosis = diagnosis?.trim()?.ifBlank { null },
            vetCostYuan = costYuan,
            note = note?.trim()?.ifBlank { null },
            updatedAt = now(),
        )
        val id = if (existing == null) recordDao.insert(record) else {
            recordDao.update(record)
            existing.id
        }
        val names = keepPhotoNames + newPhotoUris.mapNotNull { photoStore.import(it) }
        photoDao.deleteByRecordId(id)
        if (names.isNotEmpty()) {
            photoDao.insertAll(names.mapIndexed { index, name ->
                RecordPhotoEntity(recordId = id, fileName = name, sortOrder = index)
            })
        }
        return id
    }

    suspend fun deleteTag(id: Long) {
        tagDao.deleteCustom(id)
    }

    suspend fun typeOrder(): List<RecordType> {
        val saved = settingsDao.get(SettingsKeys.TYPE_ORDER)
            ?.split(",")
            ?.mapNotNull { name -> RecordType.entries.firstOrNull { it.name == name } }
            ?.distinct()
            .orEmpty()
        return saved + RecordType.entries.filterNot { it in saved }
    }

    suspend fun saveTypeOrder(order: List<RecordType>) {
        settingsDao.put(SettingEntity(SettingsKeys.TYPE_ORDER, order.joinToString(",") { it.name }))
    }

    suspend fun addTag(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        tagDao.insertIgnore(
            AnomalyTagEntity(name = trimmed, isPreset = false, sortOrder = tagDao.maxSortOrder() + 1),
        )
    }

    suspend fun photoNames(recordId: Long): List<String> =
        photoDao.observeByRecord(recordId).let { flow -> firstValue(flow).map { it.fileName } }

    fun photoFile(name: String): File = photoStore.file(name)

    /** 异常照片墙：异常记录的照片按时间倒序展平，磁盘缺失的跳过 */
    suspend fun anomalyPhotos(): List<AnomalyPhotoItem> = withContext(Dispatchers.IO) {
        val records = recordDao.getByType(RecordType.ANOMALY)
        if (records.isEmpty()) return@withContext emptyList()
        val grouped = photoDao.getByRecordIds(records.map { it.id }).groupBy { it.recordId }
        records.flatMap { record ->
            grouped[record.id].orEmpty().mapNotNull { photo ->
                photoFile(photo.fileName)
                    .takeIf { it.isFile }
                    ?.let { AnomalyPhotoItem(record, it) }
            }
        }
    }

    suspend fun importPhoto(uri: Uri): String? = photoStore.import(uri)

    // ---------- 删除与撤销 ----------

    suspend fun recordById(id: Long): RecordEntity? = recordDao.getById(id)

    suspend fun deleteWithSnapshot(id: Long): RecordSnapshot? {
        val record = recordDao.getById(id) ?: return null
        val photos = firstValue(photoDao.observeByRecord(id))
        recordDao.deleteById(id)
        requestWidgetRefresh()
        return RecordSnapshot(record, photos)
    }

    suspend fun restore(snapshot: RecordSnapshot) {
        val restored = snapshot.record.copy(id = 0, updatedAt = now())
        val newId = recordDao.insert(restored)
        if (snapshot.photos.isNotEmpty()) {
            photoDao.insertAll(
                snapshot.photos.mapIndexed { index, photo ->
                    photo.copy(id = 0, recordId = newId, sortOrder = index)
                },
            )
        }
        requestWidgetRefresh()
    }

    private suspend fun <T> firstValue(flow: Flow<T>): T = flow.first()

    private fun Long.toLocalDate(): LocalDate =
        java.time.Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

    companion object {
        const val NOTIFY_DAYS_AHEAD = 3L

        /** 刷牙周期允许范围与默认值（牙结石护理建议 2–3 天一次） */
        const val MIN_BRUSH_CYCLE = 1
        const val MAX_BRUSH_CYCLE = 30
        const val DEFAULT_BRUSH_CYCLE = 2
        const val DEFAULT_BRUSH_REMIND_HOUR = 10
    }
}

/** 照片存储：长边 2560px、JPEG 90%（设计规范 §2 与数据模型 §5） */
class PhotoStore(private val context: Context) {

    private val dir: File
        get() = File(context.filesDir, "photos").apply { mkdirs() }

    fun file(name: String): File = File(dir, name)

    suspend fun import(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 2560 * 2) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null

            val longSide = max(decoded.width, decoded.height)
            val scaled = if (longSide > 2560) {
                val ratio = 2560f / longSide
                Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).roundToInt(), (decoded.height * ratio).roundToInt(), true)
            } else {
                decoded
            }

            val name = "r_${System.currentTimeMillis()}_${(0..999).random()}.jpg"
            FileOutputStream(File(dir, name)).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            if (scaled !== decoded) decoded.recycle()
            scaled.recycle()
            name
        }.getOrNull()
    }
}
