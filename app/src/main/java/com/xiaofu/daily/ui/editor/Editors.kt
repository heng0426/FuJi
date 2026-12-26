package com.xiaofu.daily.ui.editor

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaofu.daily.R
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.BrushCooperationLabels
import com.xiaofu.daily.data.local.model.DewormKind
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.data.local.model.Severity
import com.xiaofu.daily.data.local.model.decodeMomentTags
import com.xiaofu.daily.ui.components.BigNumberField
import com.xiaofu.daily.ui.components.CustomTagDialog
import com.xiaofu.daily.ui.components.DateOnlyPickerDialog
import com.xiaofu.daily.ui.components.DateTimePickerDialog
import com.xiaofu.daily.ui.components.LocalPhotoViewerHost
import com.xiaofu.daily.ui.components.MotionPhotoBadge
import com.xiaofu.daily.ui.components.MotionPhotoCache
import com.xiaofu.daily.ui.components.ViewerPhoto
import com.xiaofu.daily.ui.components.decodePhotoBitmap
import com.xiaofu.daily.ui.components.FormLabel
import com.xiaofu.daily.ui.components.NoteFieldBox
import com.xiaofu.daily.ui.components.PickerRow
import com.xiaofu.daily.ui.components.PillChip
import com.xiaofu.daily.ui.components.PrimaryButton
import com.xiaofu.daily.ui.components.RoundIconButton
import com.xiaofu.daily.ui.components.SegmentedRow
import com.xiaofu.daily.ui.components.TextFieldBox
import com.xiaofu.daily.ui.format.Fmt
import com.xiaofu.daily.ui.today.TodayViewModel
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun EditorScaffold(
    title: String,
    onBack: () -> Unit,
    primaryText: String = "保存记录",
    primaryEnabled: Boolean = true,
    onSave: () -> Unit,
    /** 标题栏右侧动作（如刷牙页跳转护理周期/统计）；默认没有 */
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(R.drawable.ic_ms_arrow_back, onBack, contentDescription = "返回")
            Text(
                title,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 12.dp),
            )
            if (actions != null) {
                Spacer(Modifier.weight(1f))
                actions()
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
        Box(
            Modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 20.dp),
        ) {
            PrimaryButton(primaryText, onSave, enabled = primaryEnabled)
        }
    }
}

private fun nowMillis(): Long = System.currentTimeMillis()

// ===================== 体重 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WeightEditor(vm: TodayViewModel, record: RecordEntity?, initialOccurredAt: Long? = null, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var jinText by remember {
        mutableStateOf(record?.weightGrams?.let { String.format(Locale.CHINA, "%.1f", it / 500.0) } ?: "")
    }
    LaunchedEffect(record) {
        if (record == null && jinText.isBlank()) {
            vm.lastWeightGrams()?.let {
                jinText = String.format(Locale.CHINA, "%.1f", it / 500.0)
            }
        }
    }
    var note by remember { mutableStateOf(record?.note ?: "") }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var showPicker by remember { mutableStateOf(false) }

    var existingPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var newUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(record?.id) {
        existingPhotos = record?.let { vm.photoNames(it.id) } ?: emptyList()
    }

    val viewerHost = LocalPhotoViewerHost.current
    val context = LocalContext.current
    // 点击缩略图全屏预览：已有照片直接映射，新选的照片先落成缓存文件
    val openPhotoPreview: (Int) -> Unit = { index ->
        scope.launch {
            val files = buildList {
                existingPhotos.forEach { name -> vm.photoFile(name)?.let { add(it) } }
                newUris.forEach { uri -> previewFileOf(context, uri)?.let { add(it) } }
            }
            if (files.isNotEmpty()) {
                viewerHost?.show(files.map { ViewerPhoto(it) }, index.coerceIn(0, files.lastIndex))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        newUris = newUris + picked
    }

    val jin = jinText.toDoubleOrNull()
    val valid = jin != null && jin in 0.1..50.0

    EditorScaffold(
        title = if (record == null) "记录体重" else "编辑体重",
        onBack = onBack,
        primaryEnabled = valid,
        onSave = {
            val value = jin
            if (value != null) {
                scope.launch {
                    vm.saveWeight(
                        grams = (value * 500).roundToInt(),
                        note = note.ifBlank { null },
                        existing = record,
                        at = occurredAt,
                        photos = newUris,
                        keepPhotoNames = existingPhotos,
                    )
                    onBack()
                }
            }
        },
    ) {
        FormLabel("体重", badge = "必填")
        BigNumberField(
            value = jinText,
            onValueChange = { jinText = it },
            unit = "斤",
            placeholder = "0.0",
            allowDecimal = true,
        )
        PickerRow("时间", Fmt.detailTime(occurredAt)) { showPicker = true }
        FormLabel("照片", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            existingPhotos.forEachIndexed { index, fileName ->
                PhotoTile(
                    file = vm.photoFile(fileName),
                    onRemove = { existingPhotos = existingPhotos - fileName },
                    onClick = { openPhotoPreview(index) },
                )
            }
            newUris.forEachIndexed { index, uri ->
                PhotoTile(
                    uri = uri,
                    onRemove = { newUris = newUris - uri },
                    onClick = { openPhotoPreview(existingPhotos.size + index) },
                )
            }
            AddPhotoTile {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        FormLabel("备注", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = note, onValueChange = { note = it }, placeholder = "")
    }

    if (showPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showPicker = false },
            onPick = { millis -> occurredAt = millis },
        )
    }
}

// ===================== 驱虫 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DewormEditor(vm: TodayViewModel, record: RecordEntity?, initialOccurredAt: Long? = null, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kindIndex by remember { mutableIntStateOf(if (record?.dewormKind == DewormKind.EXTERNAL) 1 else 0) }
    var medicine by remember { mutableStateOf(record?.medicine ?: "") }
    var note by remember { mutableStateOf(record?.note ?: "") }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var nextDueDay by remember { mutableStateOf(record?.nextDueDate) }
    var cycleDays by remember { mutableIntStateOf(if (kindIndex == 1) 30 else 90) }
    var showOccurredPicker by remember { mutableStateOf(false) }
    var showDuePicker by remember { mutableStateOf(false) }
    var medicineTags by remember { mutableStateOf<List<String>>(emptyList()) }
    var showCustomTag by remember { mutableStateOf(false) }
    var customTagName by remember { mutableStateOf("") }
    var pendingDeleteTag by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { medicineTags = vm.medicineTags() }

    val kind = if (kindIndex == 1) DewormKind.EXTERNAL else DewormKind.INTERNAL
    LaunchedEffect(kindIndex) {
        cycleDays = vm.dewormCycleDays(kind)
        if (record?.nextDueDate == null) {
            nextDueDay = Fmt.date(occurredAt).plusDays(cycleDays.toLong()).toEpochDay()
        }
    }

    EditorScaffold(
        title = if (record == null) "记录驱虫" else "编辑驱虫",
        onBack = onBack,
        onSave = {
            scope.launch {
                vm.saveDeworm(kind, medicine.ifBlank { null }, nextDueDay, note.ifBlank { null }, record, occurredAt)
                onBack()
            }
        },
    ) {
        FormLabel("类型", badge = "必填")
        SegmentedRow(
            options = listOf("内驱", "外驱"),
            selectedIndex = kindIndex,
            onSelect = { kindIndex = it },
        )
        FormLabel("药品名", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        TextFieldBox(value = medicine, onValueChange = { medicine = it }, placeholder = "例如：海乐妙")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            medicineTags.forEach { tag ->
                PillChip(
                    text = tag,
                    selected = medicine == tag,
                    onClick = { medicine = tag },
                    onLongClick = { pendingDeleteTag = tag },
                )
            }
            PillChip(
                text = "自定义",
                selected = false,
                onClick = { showCustomTag = true },
                leadingIconRes = R.drawable.ic_ms_add,
            )
        }
        PickerRow("驱虫时间", Fmt.detailTime(occurredAt)) { showOccurredPicker = true }
        PickerRow(
            "下次到期",
            nextDueDay?.let { "${Fmt.fullDate(it)}（$cycleDays 天周期）" } ?: "未设置",
        ) { showDuePicker = true }
        FormLabel("备注", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = note, onValueChange = { note = it }, placeholder = "")
    }

    if (showOccurredPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showOccurredPicker = false },
            onPick = { millis ->
                val oldDay = Fmt.date(occurredAt).toEpochDay()
                occurredAt = millis
                // 未手动改写的到期日（= 旧日期 + 周期）按新日期随周期平移；手动改写过的保持不变
                if (nextDueDay == oldDay + cycleDays) {
                    nextDueDay = Fmt.date(millis).plusDays(cycleDays.toLong()).toEpochDay()
                }
            },
        )
    }
    if (showDuePicker) {
        DateOnlyPickerDialog(
            initialDay = nextDueDay ?: LocalDate.now().toEpochDay(),
            onDismiss = { showDuePicker = false },
            onPick = { day -> nextDueDay = day },
        )
    }

    if (showCustomTag) {
        CustomTagDialog(
            value = customTagName,
            onValueChange = { customTagName = it },
            onDismiss = { showCustomTag = false; customTagName = "" },
            onConfirm = {
                val name = customTagName.trim()
                if (name.isNotEmpty()) {
                    scope.launch {
                        vm.addMedicineTag(name)
                        medicineTags = vm.medicineTags()
                        medicine = name
                        showCustomTag = false
                        customTagName = ""
                    }
                }
            },
            title = "自定义药品",
            placeholder = "例如：海乐妙",
        )
    }

    pendingDeleteTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTag = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除药品", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
            text = { Text("删除常用药品「$tag」？", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteTag = null
                    scope.launch {
                        vm.removeMedicineTag(tag)
                        medicineTags = medicineTags - tag
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTag = null }) { Text("取消") }
            },
        )
    }
}

// ===================== 疫苗 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VaccineEditor(vm: TodayViewModel, record: RecordEntity?, initialOccurredAt: Long? = null, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(record?.vaccineName ?: "") }
    var note by remember { mutableStateOf(record?.note ?: "") }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var nextDueDay by remember { mutableStateOf(record?.nextDueDate) }
    var showOccurredPicker by remember { mutableStateOf(false) }
    var showDuePicker by remember { mutableStateOf(false) }
    var vaccineTags by remember { mutableStateOf<List<String>>(emptyList()) }
    var showCustomTag by remember { mutableStateOf(false) }
    var customTagName by remember { mutableStateOf("") }
    var pendingDeleteTag by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { vaccineTags = vm.vaccineTags() }

    EditorScaffold(
        title = if (record == null) "记录疫苗" else "编辑疫苗",
        onBack = onBack,
        primaryEnabled = name.isNotBlank(),
        onSave = {
            scope.launch {
                vm.saveVaccine(name.trim(), nextDueDay, note.ifBlank { null }, record, occurredAt)
                onBack()
            }
        },
    ) {
        FormLabel("疫苗名称", badge = "必填")
        TextFieldBox(value = name, onValueChange = { name = it }, placeholder = "例如：猫三联 / 狂犬疫苗")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            vaccineTags.forEach { tag ->
                PillChip(
                    text = tag,
                    selected = name.trim() == tag,
                    onClick = { name = tag },
                    onLongClick = { pendingDeleteTag = tag },
                )
            }
            PillChip(
                text = "自定义",
                selected = false,
                onClick = { showCustomTag = true },
                leadingIconRes = R.drawable.ic_ms_add,
            )
        }
        PickerRow("接种时间", Fmt.detailTime(occurredAt)) { showOccurredPicker = true }
        FormLabel("下次接种", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillChip("1 年后", selected = false, onClick = {
                nextDueDay = Fmt.date(occurredAt).plusYears(1).toEpochDay()
            })
            PillChip("3 年后", selected = false, onClick = {
                nextDueDay = Fmt.date(occurredAt).plusYears(3).toEpochDay()
            })
            if (nextDueDay != null) {
                PillChip("清除", selected = false, onClick = { nextDueDay = null })
            }
        }
        PickerRow("下次接种日期", nextDueDay?.let { Fmt.fullDate(it) } ?: "未设置") { showDuePicker = true }
        FormLabel("备注", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = note, onValueChange = { note = it }, placeholder = "")
    }

    if (showOccurredPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showOccurredPicker = false },
            onPick = { millis ->
                val oldDate = Fmt.date(occurredAt)
                occurredAt = millis
                val newDate = Fmt.date(millis)
                // 快捷选项（1年/3年）产生的下次接种日期随接种日期平移；手动自定义的保持不变
                nextDueDay = when (nextDueDay) {
                    oldDate.plusYears(1).toEpochDay() -> newDate.plusYears(1).toEpochDay()
                    oldDate.plusYears(3).toEpochDay() -> newDate.plusYears(3).toEpochDay()
                    else -> nextDueDay
                }
            },
        )
    }
    if (showDuePicker) {
        DateOnlyPickerDialog(
            initialDay = nextDueDay ?: Fmt.date(occurredAt).toEpochDay(),
            onDismiss = { showDuePicker = false },
            onPick = { day -> nextDueDay = day },
        )
    }

    if (showCustomTag) {
        CustomTagDialog(
            value = customTagName,
            onValueChange = { customTagName = it },
            onDismiss = { showCustomTag = false; customTagName = "" },
            onConfirm = {
                val tag = customTagName.trim()
                if (tag.isNotEmpty()) {
                    scope.launch {
                        vm.addVaccineTag(tag)
                        vaccineTags = vm.vaccineTags()
                        name = tag
                        showCustomTag = false
                        customTagName = ""
                    }
                }
            },
            title = "自定义疫苗",
            placeholder = "例如：猫三联",
        )
    }

    pendingDeleteTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTag = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除疫苗", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
            text = { Text("删除常用疫苗「$tag」？", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteTag = null
                    scope.launch {
                        vm.removeVaccineTag(tag)
                        vaccineTags = vaccineTags - tag
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTag = null }) { Text("取消") }
            },
        )
    }
}

// ===================== 异常 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnomalyEditor(vm: TodayViewModel, record: RecordEntity?, initialOccurredAt: Long? = null, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tags by vm.tags.collectAsState()
    var category by remember { mutableStateOf(record?.anomalyCategory ?: "") }
    var severityIndex by remember {
        mutableIntStateOf(
            when (record?.severity) {
                Severity.LIGHT -> 0
                Severity.MEDIUM -> 1
                Severity.HEAVY -> 2
                // 严重程度为必填，未填时默认「轻」
                null -> 0
            },
        )
    }
    var note by remember { mutableStateOf(record?.note ?: "") }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var showCustomDialog by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var pendingDeleteTag by remember {
        mutableStateOf<com.xiaofu.daily.data.local.entity.AnomalyTagEntity?>(null)
    }
    var showPicker by remember { mutableStateOf(false) }

    var existingPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var newUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(record?.id) {
        existingPhotos = record?.let { vm.photoNames(it.id) } ?: emptyList()
    }

    val viewerHost = LocalPhotoViewerHost.current
    val context = LocalContext.current
    // 点击缩略图全屏预览：已有照片直接映射，新选的照片先落成缓存文件
    val openPhotoPreview: (Int) -> Unit = { index ->
        scope.launch {
            val files = buildList {
                existingPhotos.forEach { name -> vm.photoFile(name)?.let { add(it) } }
                newUris.forEach { uri -> previewFileOf(context, uri)?.let { add(it) } }
            }
            if (files.isNotEmpty()) {
                viewerHost?.show(files.map { ViewerPhoto(it) }, index.coerceIn(0, files.lastIndex))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        newUris = newUris + picked
    }

    EditorScaffold(
        title = if (record == null) "记录异常" else "编辑异常",
        onBack = onBack,
        primaryEnabled = category.isNotBlank(),
        onSave = {
            scope.launch {
                vm.saveAnomaly(
                    category = category,
                    severity = when (severityIndex) {
                        0 -> Severity.LIGHT
                        1 -> Severity.MEDIUM
                        2 -> Severity.HEAVY
                        else -> null
                    },
                    note = note.ifBlank { null },
                    photos = newUris,
                    existing = record,
                    keepPhotoNames = existingPhotos,
                    at = occurredAt,
                )
                onBack()
            }
        },
    ) {
        FormLabel("分类", badge = "必填")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 历史记录的分类可能已从标签库删除：仍显示为选中 chip，避免编辑时“无分类”
            if (category.isNotBlank() && tags.none { it.name == category }) {
                PillChip(text = category, selected = true, onClick = {})
            }
            tags.forEach { tag ->
                PillChip(
                    text = tag.name,
                    selected = category == tag.name,
                    onClick = { category = tag.name },
                    onLongClick = if (tag.isPreset) null else ({ pendingDeleteTag = tag }),
                )
            }
            PillChip(
                text = "自定义",
                selected = false,
                onClick = { showCustomDialog = true },
                leadingIconRes = R.drawable.ic_ms_add,
            )
        }
        FormLabel("严重程度", badge = "必填")
        SegmentedRow(
            options = listOf("轻", "中", "重"),
            selectedIndex = severityIndex,
            onSelect = { index -> severityIndex = index },
        )
        PickerRow("时间", Fmt.detailTime(occurredAt)) { showPicker = true }
        FormLabel("照片", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            existingPhotos.forEachIndexed { index, fileName ->
                PhotoTile(
                    file = vm.photoFile(fileName),
                    onRemove = { existingPhotos = existingPhotos - fileName },
                    onClick = { openPhotoPreview(index) },
                )
            }
            newUris.forEachIndexed { index, uri ->
                PhotoTile(
                    uri = uri,
                    onRemove = { newUris = newUris - uri },
                    onClick = { openPhotoPreview(existingPhotos.size + index) },
                )
            }
            AddPhotoTile {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        FormLabel("备注", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = note, onValueChange = { note = it }, placeholder = "")
    }

    if (showPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showPicker = false },
            onPick = { millis -> occurredAt = millis },
        )
    }

    pendingDeleteTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTag = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除分类", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
            text = { Text("删除自定义分类「${tag.name}」？历史记录不受影响。", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    val removed = tag.name
                    pendingDeleteTag = null
                    scope.launch {
                        vm.deleteTag(tag.id)
                        if (category == removed) {
                            category = tags.firstOrNull { it.isPreset }?.name ?: ""
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTag = null }) { Text("取消") }
            },
        )
    }

    if (showCustomDialog) {
        com.xiaofu.daily.ui.components.CustomTagDialog(
            value = customName,
            onValueChange = { customName = it },
            onDismiss = { showCustomDialog = false; customName = "" },
            onConfirm = {
                val name = customName.trim()
                if (name.isNotEmpty()) {
                    scope.launch {
                        vm.addTag(name)
                        category = name
                        showCustomDialog = false
                        customName = ""
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VetEditor(vm: TodayViewModel, record: RecordEntity?, initialOccurredAt: Long? = null, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var hospital by remember { mutableStateOf(record?.vetHospital ?: "") }
    var doctor by remember { mutableStateOf(record?.vetDoctor ?: "") }
    var diagnosis by remember { mutableStateOf(record?.vetDiagnosis ?: "") }
    var cost by remember { mutableStateOf(record?.vetCostYuan?.toString() ?: "") }
    var note by remember { mutableStateOf(record?.note ?: "") }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var showPicker by remember { mutableStateOf(false) }

    var existingPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var newUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(record?.id) {
        existingPhotos = record?.let { vm.photoNames(it.id) } ?: emptyList()
    }

    val viewerHost = LocalPhotoViewerHost.current
    val context = LocalContext.current
    // 点击缩略图全屏预览：已有照片直接映射，新选的照片先落成缓存文件
    val openPhotoPreview: (Int) -> Unit = { index ->
        scope.launch {
            val files = buildList {
                existingPhotos.forEach { name -> vm.photoFile(name)?.let { add(it) } }
                newUris.forEach { uri -> previewFileOf(context, uri)?.let { add(it) } }
            }
            if (files.isNotEmpty()) {
                viewerHost?.show(files.map { ViewerPhoto(it) }, index.coerceIn(0, files.lastIndex))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        newUris = newUris + picked
    }

    EditorScaffold(
        title = if (record == null) "记录就诊" else "编辑就诊",
        onBack = onBack,
        primaryEnabled = hospital.isNotBlank() || diagnosis.isNotBlank(),
        onSave = {
            scope.launch {
                vm.saveVet(
                    hospital = hospital,
                    doctor = doctor,
                    diagnosis = diagnosis,
                    costYuan = cost.toIntOrNull(),
                    note = note.ifBlank { null },
                    photos = newUris,
                    existing = record,
                    keepPhotoNames = existingPhotos,
                    at = occurredAt,
                )
                onBack()
            }
        },
    ) {
        val optional = MaterialTheme.colorScheme.onSurfaceVariant
        FormLabel("医院", badge = "选填", badgeColor = optional)
        TextFieldBox(
            value = hospital,
            onValueChange = { hospital = it },
            placeholder = "例如：XX 宠物医院",
        )
        FormLabel("医生", badge = "选填", badgeColor = optional)
        TextFieldBox(
            value = doctor,
            onValueChange = { doctor = it },
            placeholder = "例如：张医生",
        )
        FormLabel("诊断", badge = "选填", badgeColor = optional)
        TextFieldBox(
            value = diagnosis,
            onValueChange = { diagnosis = it },
            placeholder = "例如：肠胃炎，开了 5 天药",
            singleLine = false,
        )
        FormLabel("费用", badge = "选填", badgeColor = optional)
        BigNumberField(
            value = cost,
            onValueChange = { cost = it },
            unit = "元",
            placeholder = "0",
        )
        PickerRow("时间", Fmt.detailTime(occurredAt)) { showPicker = true }
        FormLabel("照片", badge = "选填", badgeColor = optional)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            existingPhotos.forEachIndexed { index, fileName ->
                PhotoTile(
                    file = vm.photoFile(fileName),
                    onRemove = { existingPhotos = existingPhotos - fileName },
                    onClick = { openPhotoPreview(index) },
                )
            }
            newUris.forEachIndexed { index, uri ->
                PhotoTile(
                    uri = uri,
                    onRemove = { newUris = newUris - uri },
                    onClick = { openPhotoPreview(existingPhotos.size + index) },
                )
            }
            AddPhotoTile {
                picker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
        }
        FormLabel("备注", badge = "选填", badgeColor = optional)
        NoteFieldBox(
            value = note,
            onValueChange = { note = it },
            placeholder = "",
        )
    }

    if (showPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showPicker = false },
            onPick = { millis -> occurredAt = millis },
        )
    }
}

/** 把待保存的 Uri 落成缓存文件，好复用只接受 File 的全屏预览 */
private suspend fun previewFileOf(context: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
    runCatching {
        val dir = File(context.cacheDir, "photo_preview").apply { mkdirs() }
        val file = File(dir, "p_${uri.toString().hashCode()}.jpg")
        if (!file.isFile || file.length() == 0L) {
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching null
        }
        file
    }.getOrNull()
}

@Composable
private fun PhotoTile(
    file: File? = null,
    uri: Uri? = null,
    onRemove: () -> Unit,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file?.path, uri) {
        value = withContext(Dispatchers.IO) {
            when {
                file != null -> decodePhotoBitmap(file, maxSide = 320)
                uri != null -> decodePhotoBitmap(context, uri, maxSide = 320)
                else -> null
            }
        }
    }
    val isMotion by produceState(initialValue = false, file?.path, uri) {
        value = withContext(Dispatchers.IO) {
            when {
                file != null -> MotionPhotoCache.isMotionPhoto(file)
                uri != null -> MotionPhotoCache.isMotionPhoto(context, uri)
                else -> false
            }
        }
    }
    Box(
        Modifier
            .size(72.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceVariant)
            .border(1.dp, cs.outline, RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        if (bitmap != null) {
            Image(bitmap!!, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                painterResource(R.drawable.ic_ms_image),
                contentDescription = null,
                modifier = Modifier.align(Alignment.Center).size(22.dp),
                tint = cs.onSurfaceVariant.copy(alpha = 0.65f),
            )
        }
        if (isMotion) {
            MotionPhotoBadge(
                compact = true,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
            )
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(ColorScrim)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_ms_close),
                contentDescription = "移除照片",
                modifier = Modifier.size(11.dp),
                tint = androidx.compose.ui.graphics.Color.White,
            )
        }
    }
}

private val ColorScrim = androidx.compose.ui.graphics.Color(0x8C000000)

@Composable
private fun AddPhotoTile(onClick: () -> Unit) {
    Box(
        Modifier
            .size(72.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.9f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_ms_add),
            contentDescription = "添加照片",
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

// ===================== 刷牙 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrushEditor(
    vm: TodayViewModel,
    record: RecordEntity?,
    initialOccurredAt: Long? = null,
    onBack: () -> Unit,
    /** 标题栏右上角：跳转口腔护理模块页（周期 / 提醒 / 统计 / 历史）；为空则不显示图标 */
    onOpenModule: (() -> Unit)? = null,
    /** 保存成功回调，参数为「是否新建」；用于首次打卡后的新手提示 */
    onSaved: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf(record?.note ?: "") }
    var toothpaste by remember { mutableStateOf(record?.brushToothpaste ?: "") }
    var mouthStatus by remember { mutableStateOf(record?.brushMouthStatus ?: "") }
    var cooperation by remember { mutableStateOf(record?.brushCooperation) }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var showPicker by remember { mutableStateOf(false) }

    var existingPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var newUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(record?.id) {
        existingPhotos = record?.let { vm.photoNames(it.id) } ?: emptyList()
    }

    val viewerHost = LocalPhotoViewerHost.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val openPhotoPreview: (Int) -> Unit = { index ->
        scope.launch {
            val files = buildList {
                existingPhotos.forEach { name -> vm.photoFile(name)?.let { add(it) } }
                newUris.forEach { uri -> previewFileOf(context, uri)?.let { add(it) } }
            }
            if (files.isNotEmpty()) {
                viewerHost?.show(files.map { ViewerPhoto(it) }, index.coerceIn(0, files.lastIndex))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        newUris = newUris + picked
    }

    EditorScaffold(
        title = if (record == null) "记录刷牙" else "编辑刷牙",
        onBack = onBack,
        actions = onOpenModule?.let { open ->
            {
                RoundIconButton(
                    iconRes = R.drawable.ic_ms_settings,
                    // 先收起键盘，避免模块页浮在输入法之上
                    onClick = {
                        focusManager.clearFocus()
                        open()
                    },
                    size = 32.dp,
                    iconSize = 16.dp,
                    contentDescription = "口腔护理设置",
                )
            }
        },
        onSave = {
            scope.launch {
                vm.saveBrush(
                    note = note.ifBlank { null },
                    photos = newUris,
                    existing = record,
                    keepPhotoNames = existingPhotos,
                    at = occurredAt,
                    cooperation = cooperation,
                    toothpaste = toothpaste.ifBlank { null },
                    mouthStatus = mouthStatus.ifBlank { null },
                )
                onSaved(record == null)
                onBack()
            }
        },
    ) {
        PickerRow("刷牙时间", Fmt.detailTime(occurredAt)) { showPicker = true }

        FormLabel("猫咪配合度", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BrushCooperationLabels.forEachIndexed { index, label ->
                val level = index + 1
                PillChip(
                    text = label,
                    selected = cooperation == level,
                    onClick = { cooperation = if (cooperation == level) null else level },
                )
            }
        }

        FormLabel("牙膏用品", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        TextFieldBox(value = toothpaste, onValueChange = { toothpaste = it.take(40) }, placeholder = "")

        FormLabel("口腔状态", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = mouthStatus, onValueChange = { mouthStatus = it }, placeholder = "")

        FormLabel("照片", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            existingPhotos.forEachIndexed { index, fileName ->
                PhotoTile(
                    file = vm.photoFile(fileName),
                    onRemove = { existingPhotos = existingPhotos - fileName },
                    onClick = { openPhotoPreview(index) },
                )
            }
            newUris.forEachIndexed { index, uri ->
                PhotoTile(
                    uri = uri,
                    onRemove = { newUris = newUris - uri },
                    onClick = { openPhotoPreview(existingPhotos.size + index) },
                )
            }
            AddPhotoTile {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        FormLabel("备注", badge = "选填", badgeColor = MaterialTheme.colorScheme.onSurfaceVariant)
        NoteFieldBox(value = note, onValueChange = { note = it }, placeholder = "")
    }

    if (showPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showPicker = false },
            onPick = { millis -> occurredAt = millis },
        )
    }
}

// ===================== 碎碎念 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MomentEditor(
    vm: TodayViewModel,
    record: RecordEntity?,
    initialOccurredAt: Long? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf(record?.note ?: "") }
    var selectedTags by remember { mutableStateOf(decodeMomentTags(record?.momentTags)) }
    var availableTags by remember { mutableStateOf<List<String>>(emptyList()) }
    var occurredAt by remember { mutableStateOf(record?.occurredAt ?: initialOccurredAt ?: nowMillis()) }
    var showPicker by remember { mutableStateOf(false) }
    var showCustomTag by remember { mutableStateOf(false) }
    var customTagName by remember { mutableStateOf("") }
    var pendingDeleteTag by remember { mutableStateOf<String?>(null) }

    var existingPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var newUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(Unit) { availableTags = vm.momentTags() }
    LaunchedEffect(record?.id) {
        existingPhotos = record?.let { vm.photoNames(it.id) } ?: emptyList()
    }

    val viewerHost = LocalPhotoViewerHost.current
    val context = LocalContext.current
    val openPhotoPreview: (Int) -> Unit = { index ->
        scope.launch {
            val files = buildList {
                existingPhotos.forEach { name -> vm.photoFile(name)?.let { add(it) } }
                newUris.forEach { uri -> previewFileOf(context, uri)?.let { add(it) } }
            }
            if (files.isNotEmpty()) {
                viewerHost?.show(files.map { ViewerPhoto(it) }, index.coerceIn(0, files.lastIndex))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        newUris = newUris + picked
    }

    val canSave = note.isNotBlank() || existingPhotos.isNotEmpty() || newUris.isNotEmpty()

    EditorScaffold(
        title = if (record == null) "写碎碎念" else "编辑碎碎念",
        onBack = onBack,
        primaryText = if (record == null) "保存记录" else "保存修改",
        primaryEnabled = canSave,
        onSave = {
            if (!canSave) return@EditorScaffold
            scope.launch {
                vm.saveMoment(
                    note = note.trim().ifBlank { null },
                    tags = selectedTags,
                    photos = newUris,
                    existing = record,
                    keepPhotoNames = existingPhotos,
                    at = occurredAt,
                )
                onBack()
            }
        },
    ) {
        val optional = MaterialTheme.colorScheme.onSurfaceVariant
        FormLabel("想法", badge = "与照片至少填一项", badgeColor = optional)
        NoteFieldBox(
            value = note,
            onValueChange = { note = it },
            placeholder = "记下此刻小福的日常或想法…",
            height = 132.dp,
        )

        FormLabel("照片", badge = "选填", badgeColor = optional)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            existingPhotos.forEachIndexed { index, fileName ->
                PhotoTile(
                    file = vm.photoFile(fileName),
                    onRemove = { existingPhotos = existingPhotos - fileName },
                    onClick = { openPhotoPreview(index) },
                )
            }
            newUris.forEachIndexed { index, uri ->
                PhotoTile(
                    uri = uri,
                    onRemove = { newUris = newUris - uri },
                    onClick = { openPhotoPreview(existingPhotos.size + index) },
                )
            }
            AddPhotoTile {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }

        FormLabel("心情 / 场景", badge = "选填 · 可多选", badgeColor = optional)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 历史记录里的标签若已从标签库删除，仍展示为已选中以便编辑与取消
            val shownTags = availableTags + selectedTags.filterNot { it in availableTags }
            shownTags.forEach { tag ->
                val isInLibrary = tag in availableTags
                val isSelected = tag in selectedTags
                PillChip(
                    text = tag,
                    selected = isSelected,
                    onClick = {
                        selectedTags = if (isSelected) selectedTags - tag else selectedTags + tag
                    },
                    onLongClick = if (isInLibrary) ({ pendingDeleteTag = tag }) else null,
                )
            }
            PillChip(
                text = "自定义",
                selected = false,
                onClick = { showCustomTag = true },
                leadingIconRes = R.drawable.ic_ms_add,
            )
        }

        PickerRow("时间", Fmt.detailTime(occurredAt)) { showPicker = true }
    }

    if (showPicker) {
        DateTimePickerDialog(
            initialMillis = occurredAt,
            onDismiss = { showPicker = false },
            onPick = { millis -> occurredAt = millis },
        )
    }

    if (showCustomTag) {
        CustomTagDialog(
            value = customTagName,
            onValueChange = { customTagName = it.take(12) },
            onDismiss = {
                showCustomTag = false
                customTagName = ""
            },
            onConfirm = {
                val name = customTagName.trim()
                if (name.isNotEmpty()) {
                    scope.launch {
                        vm.addMomentTag(name)
                        availableTags = vm.momentTags()
                        if (name !in selectedTags) selectedTags = selectedTags + name
                        showCustomTag = false
                        customTagName = ""
                    }
                }
            },
            title = "自定义标签",
            placeholder = "例如：晒太阳",
        )
    }

    pendingDeleteTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTag = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除标签", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
            text = { Text("删除标签「$tag」？已记录的历史不受影响。", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteTag = null
                    scope.launch {
                        vm.removeMomentTag(tag)
                        availableTags = vm.momentTags()
                        selectedTags = selectedTags - tag
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTag = null }) { Text("取消") }
            },
        )
    }
}
