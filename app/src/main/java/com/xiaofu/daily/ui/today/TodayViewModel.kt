package com.xiaofu.daily.ui.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.xiaofu.daily.AppContainer
import com.xiaofu.daily.data.BrushStatus
import com.xiaofu.daily.data.DaySummary
import com.xiaofu.daily.data.DueInfo
import com.xiaofu.daily.data.RecordRepository
import com.xiaofu.daily.data.RecordSnapshot
import com.xiaofu.daily.data.local.entity.AnomalyTagEntity
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.DewormKind
import com.xiaofu.daily.data.local.model.MealKind
import com.xiaofu.daily.data.local.model.QuickAction
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.data.local.model.Severity
import android.net.Uri
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(private val repo: RecordRepository) : ViewModel() {

    private val pageSize = 100
    private val limit = MutableStateFlow(pageSize)

    val records: StateFlow<List<RecordEntity>> = limit
        .flatMapLatest { repo.observeTimeline(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val hasMore: StateFlow<Boolean> = combine(records, limit) { list, lim -> list.size >= lim }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val summary: StateFlow<DaySummary> = repo.observeDaySummary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DaySummary())

    val due: StateFlow<DueInfo?> = repo.observeDueSoon()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 图表：从最早记录（最多一年）到今天，按天聚合，窗口按天拖动回看 */
    val chart: StateFlow<ChartSeries> = repo.observeRecentDays(365)
        .map { (today, records) -> buildChartSeries(today, records) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            ChartSeries.empty(LocalDate.now()),
        )

    val tags: StateFlow<List<AnomalyTagEntity>> = repo.observeTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 首页快捷与「更多」页 9 项顺序（前 3 项固定显示在首页） */
    val quickActions: StateFlow<List<QuickAction>> = repo.observeQuickActionOrder()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QuickAction.entries.toList())

    /** 当前时间线中所有碎碎念的照片文件名映射（批量观察，防滚动逐行查询） */
    val momentPhotos: StateFlow<Map<Long, List<String>>> = records
        .map { list -> list.filter { it.type == RecordType.MOMENT }.map { it.id } }
        .distinctUntilChanged()
        .flatMapLatest { ids -> repo.observePhotosByRecordIds(ids) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun saveQuickActionOrder(order: List<QuickAction>) {
        viewModelScope.launch { repo.saveQuickActionOrder(order) }
    }

    fun loadMore() {
        if (hasMore.value) limit.value += pageSize
    }

    suspend fun lastWaterMl(): Int = repo.lastWaterMl()

    suspend fun servingGrams(kind: MealKind = MealKind.MAIN): Int = repo.servingGrams(kind)

    suspend fun lastServings(kind: MealKind = MealKind.MAIN): Int = repo.lastServings(kind)

    suspend fun lastWeightGrams(): Int? = repo.lastWeightGrams()

    suspend fun foodPresets(): List<com.xiaofu.daily.data.FoodPreset> = repo.foodPresets()

    suspend fun addFoodPreset(name: String, servings: Int) = repo.addFoodPreset(name, servings)

    suspend fun deleteTag(id: Long) = repo.deleteTag(id)

    suspend fun lastSnackType(): String? = repo.lastSnackType()

    suspend fun dewormCycleDays(kind: DewormKind): Int = repo.dewormCycleDays(kind)

    suspend fun medicineTags(): List<String> = repo.nameTags(com.xiaofu.daily.data.SettingsKeys.DEWORM_MEDICINE_TAGS)

    suspend fun vaccineTags(): List<String> = repo.nameTags(com.xiaofu.daily.data.SettingsKeys.VACCINE_NAME_TAGS)

    suspend fun addMedicineTag(name: String) =
        repo.addNameTag(com.xiaofu.daily.data.SettingsKeys.DEWORM_MEDICINE_TAGS, name)

    suspend fun addVaccineTag(name: String) =
        repo.addNameTag(com.xiaofu.daily.data.SettingsKeys.VACCINE_NAME_TAGS, name)

    suspend fun removeMedicineTag(name: String) =
        repo.removeNameTag(com.xiaofu.daily.data.SettingsKeys.DEWORM_MEDICINE_TAGS, name)

    suspend fun removeVaccineTag(name: String) =
        repo.removeNameTag(com.xiaofu.daily.data.SettingsKeys.VACCINE_NAME_TAGS, name)

    suspend fun momentTags(): List<String> = repo.nameTags(com.xiaofu.daily.data.SettingsKeys.MOMENT_TAGS)

    suspend fun addMomentTag(name: String) =
        repo.addNameTag(com.xiaofu.daily.data.SettingsKeys.MOMENT_TAGS, name)

    suspend fun removeMomentTag(name: String) =
        repo.removeNameTag(com.xiaofu.daily.data.SettingsKeys.MOMENT_TAGS, name)

    suspend fun delete(record: RecordEntity): RecordSnapshot? = repo.deleteWithSnapshot(record.id)

    suspend fun deleteMany(ids: Set<Long>) {
        ids.forEach { repo.deleteWithSnapshot(it) }
    }

    suspend fun restore(snapshot: RecordSnapshot) = repo.restore(snapshot)

    suspend fun saveWater(ml: Int, existing: RecordEntity?, at: Long? = null, note: String? = null) =
        repo.saveWater(ml, at ?: existing?.occurredAt ?: System.currentTimeMillis(), existing, note)

    suspend fun saveFood(
        kind: MealKind,
        servings: Int,
        grams: Int,
        snackType: String?,
        existing: RecordEntity?,
        at: Long? = null,
        rememberDefaults: Boolean = true,
        note: String? = null,
    ) = repo.saveFood(
        kind,
        servings,
        grams,
        snackType,
        at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        existing,
        rememberDefaults,
        note,
    )

    suspend fun addTag(name: String) = repo.addTag(name)

    suspend fun saveWeight(
        grams: Int,
        note: String?,
        existing: RecordEntity?,
        at: Long? = null,
        photos: List<Uri> = emptyList(),
        keepPhotoNames: List<String> = emptyList(),
    ) = repo.saveWeight(
        grams,
        at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        note,
        existing,
        photos,
        keepPhotoNames,
    )

    suspend fun saveDeworm(
        kind: DewormKind,
        medicine: String?,
        nextDueDay: Long?,
        note: String?,
        existing: RecordEntity?,
        at: Long? = null,
    ) = repo.saveDeworm(
        kind,
        medicine,
        nextDueDay,
        at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        note,
        existing,
    )

    suspend fun saveVaccine(
        name: String,
        nextDueDay: Long?,
        note: String?,
        existing: RecordEntity?,
        at: Long? = null,
    ) = repo.saveVaccine(
        name,
        nextDueDay,
        at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        note,
        existing,
    )

    suspend fun saveAnomaly(
        category: String,
        severity: Severity?,
        note: String?,
        photos: List<Uri>,
        existing: RecordEntity?,
        keepPhotoNames: List<String>,
        at: Long? = null,
    ) = repo.saveAnomaly(
        category,
        severity,
        note,
        at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        photos,
        existing,
        keepPhotoNames,
    )

    suspend fun photoNames(recordId: Long): List<String> = repo.photoNames(recordId)

    // ---- 刷牙 ----
    val brushStatus: StateFlow<BrushStatus> = repo.observeBrushStatus()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            BrushStatus(lastAt = null, daysSince = null, cycleDays = RecordRepository.DEFAULT_BRUSH_CYCLE),
        )

    val brushRecords: StateFlow<List<RecordEntity>> = repo.observeBrushRecords()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    suspend fun saveBrush(
        note: String?,
        photos: List<Uri>,
        existing: RecordEntity?,
        keepPhotoNames: List<String>,
        at: Long? = null,
        cooperation: Int? = null,
        toothpaste: String? = null,
        mouthStatus: String? = null,
    ) = repo.saveBrush(
        note = note,
        occurredAt = at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        newPhotoUris = photos,
        existing = existing,
        keepPhotoNames = keepPhotoNames,
        cooperation = cooperation,
        toothpaste = toothpaste,
        mouthStatus = mouthStatus,
    )

    suspend fun setBrushCycleDays(days: Int) = repo.setBrushCycleDays(days)

    suspend fun setBrushRemindEnabled(enabled: Boolean) = repo.setBrushRemindEnabled(enabled)

    suspend fun brushRemindEnabled(): Boolean = repo.brushRemindEnabled()

    suspend fun brushRemindHour(): Int = repo.brushRemindHour()

    suspend fun setBrushRemindHour(hour: Int) = repo.setBrushRemindHour(hour)

    suspend fun saveVet(
        hospital: String?,
        doctor: String?,
        diagnosis: String?,
        costYuan: Int?,
        note: String?,
        photos: List<Uri>,
        existing: RecordEntity?,
        keepPhotoNames: List<String>,
        at: Long? = null,
    ) = repo.saveVet(
        hospital = hospital,
        doctor = doctor,
        diagnosis = diagnosis,
        costYuan = costYuan,
        note = note,
        occurredAt = at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        newPhotoUris = photos,
        existing = existing,
        keepPhotoNames = keepPhotoNames,
    )

    suspend fun saveMoment(
        note: String?,
        tags: List<String>,
        photos: List<Uri>,
        existing: RecordEntity?,
        keepPhotoNames: List<String>,
        at: Long? = null,
    ) = repo.saveMoment(
        note = note,
        tags = tags,
        occurredAt = at ?: existing?.occurredAt ?: System.currentTimeMillis(),
        newPhotoUris = photos,
        existing = existing,
        keepPhotoNames = keepPhotoNames,
    )

    fun photoFile(name: String) = repo.photoFile(name)

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TodayViewModel(AppContainer.repository) as T
        }
    }
}
