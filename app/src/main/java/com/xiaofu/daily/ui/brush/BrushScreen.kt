package com.xiaofu.daily.ui.brush

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaofu.daily.R
import com.xiaofu.daily.data.RecordRepository
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.ui.components.CardSurface
import com.xiaofu.daily.ui.components.PillChip
import com.xiaofu.daily.ui.components.PrimaryButton
import com.xiaofu.daily.ui.components.RecordRow
import com.xiaofu.daily.ui.components.RoundIconButton
import com.xiaofu.daily.ui.components.SecondaryButton
import com.xiaofu.daily.ui.components.TypeIcon
import com.xiaofu.daily.ui.components.bottomBarAwarePadding
import com.xiaofu.daily.ui.editor.EditorTarget
import com.xiaofu.daily.ui.format.Fmt
import com.xiaofu.daily.ui.theme.recordStyle
import com.xiaofu.daily.ui.today.DetailSheet
import com.xiaofu.daily.ui.today.TodayViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.launch

/** 周期快捷选项：2–3 天为牙结石护理的推荐区间，其余为常见替代频率 */
private val CycleOptions = listOf(1, 2, 3, 5, 7)

/**
 * 口腔护理模块页：顶部展示距上次刷牙天数与到期状态，中部为周期/提醒设置，
 * 底部为历史记录（点开可编辑或删除）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BrushScreen(
    vm: TodayViewModel,
    onBack: () -> Unit,
    onOpenEditor: (EditorTarget) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val cs = MaterialTheme.colorScheme
    val style = recordStyle(RecordType.BRUSH)
    val scope = rememberCoroutineScope()

    val status by vm.brushStatus.collectAsState()
    val records by vm.brushRecords.collectAsState()

    var remindEnabled by remember { mutableStateOf(true) }
    var remindHour by remember { mutableIntStateOf(RecordRepository.DEFAULT_BRUSH_REMIND_HOUR) }
    var detail by remember { mutableStateOf<RecordEntity?>(null) }

    LaunchedEffect(Unit) {
        remindEnabled = vm.brushRemindEnabled()
        remindHour = vm.brushRemindHour()
    }

    // 两步完成一次记录：进入模块 → 点「现在刷牙」
    val quickRecord: () -> Unit = {
        scope.launch {
            vm.saveBrush(
                note = null,
                photos = emptyList(),
                existing = null,
                keepPhotoNames = emptyList(),
                at = System.currentTimeMillis(),
            )
            onMessage("已记录一次刷牙")
        }
    }

    // 与编辑页一致：让出状态栏/刘海区域，背景仍铺满整屏（含状态栏背后）
    Column(
        modifier
            .fillMaxSize()
            .background(cs.background)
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
                "口腔护理",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = cs.onBackground,
                modifier = Modifier.padding(start = 12.dp),
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 4.dp,
                bottom = bottomBarAwarePadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hero") {
                CardSurface {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "距离上次刷牙",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        StatusPill(
                            text = when {
                                status.lastAt == null -> "还没有记录"
                                status.isDue -> "该刷牙了"
                                else -> "下次刷牙：${status.daysUntilDue}天后"
                            },
                            highlight = status.isDue,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = status.daysSince?.toString() ?: "—",
                            fontSize = 46.sp,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = if (status.daysSince != null) " 天" else "",
                            style = MaterialTheme.typography.bodyLarge,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Text(
                        text = status.lastAt?.let { "上次 ${Fmt.shortDateTime(it)}" }
                            ?: "记录一次后，这里会显示间隔天数",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton(text = "现在刷牙", onClick = quickRecord)
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(text = "详细记录", onClick = { onOpenEditor(EditorTarget.Brush()) })
                }
            }

            item(key = "stats") {
                val stats = remember(records) { brushStats(records) }
                CardSurface {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatCell("本月", "${stats.monthCount} 次", Modifier.weight(1f))
                        StatDivider()
                        StatCell(
                            "平均间隔",
                            stats.avgIntervalDays?.let { "%.1f 天".format(it) } ?: "暂无数据",
                            Modifier.weight(1f),
                        )
                        StatDivider()
                        StatCell("目标周期", "${status.cycleDays} 天", Modifier.weight(1f))
                    }
                    if (stats.avgIntervalDays == null) {
                        Text(
                            "满2次记录后自动计算",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                    }
                }
            }

            item(key = "settings") {
                CardSurface {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TypeIcon(style.iconRes, style.fg, style.bg, size = 30.dp, iconSize = 16.dp, radius = 10.dp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(
                                "刷牙周期",
                                style = MaterialTheme.typography.bodyLarge,
                                color = cs.onSurface,
                            )
                            Text(
                                "牙结石护理建议每 2–3 天一次",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CycleOptions.forEach { days ->
                            PillChip(
                                text = "每 $days 天",
                                selected = status.cycleDays == days,
                                onClick = {
                                    scope.launch {
                                        vm.setBrushCycleDays(days)
                                        onMessage("刷牙周期已设为每 $days 天")
                                    }
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outline))

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("周期提醒", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                            Text(
                                if (remindEnabled) "到达设定间隔日按设定时间推送通知" else "已关闭，不再主动提醒",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                        Switch(
                            checked = remindEnabled,
                            onCheckedChange = { enabled ->
                                remindEnabled = enabled
                                scope.launch { vm.setBrushRemindEnabled(enabled) }
                            },
                        )
                    }

                    if (remindEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "提醒时间",
                                style = MaterialTheme.typography.bodyLarge,
                                color = cs.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            HourStepper(
                                hour = remindHour,
                                onChange = { hour ->
                                    remindHour = hour
                                    scope.launch { vm.setBrushRemindHour(hour) }
                                },
                            )
                        }
                    }
                }
            }

            item(key = "history_title") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("历史记录", style = MaterialTheme.typography.titleMedium, color = cs.onBackground)
                    Spacer(Modifier.weight(1f))
                    if (records.isNotEmpty()) {
                        Text(
                            "${records.size} 次",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            if (records.isEmpty()) {
                item(key = "history_empty") {
                    CardSurface {
                        Text(
                            "还没有刷牙记录",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                        )
                    }
                }
            } else {
                item(key = "history_list") {
                    CardSurface(contentPadding = 12.dp) {
                        records.forEachIndexed { index, record ->
                            RecordRow(
                                record = record,
                                showDivider = index > 0,
                                onClick = { detail = record },
                                trailingDateTime = true,
                            )
                        }
                    }
                }
            }
        }
    }

    detail?.let { record ->
        DetailSheet(
            record = record,
            onDismiss = { detail = null },
            onReopen = { detail = it },
            onEdit = {
                detail = null
                onOpenEditor(EditorTarget.Brush(record))
            },
            onDelete = {
                detail = null
                scope.launch {
                    vm.delete(record)
                    onMessage("已删除该记录")
                }
            },
        )
    }
}

private data class BrushStats(val monthCount: Int, val avgIntervalDays: Double?)

private fun brushStats(records: List<RecordEntity>): BrushStats {
    val zone = ZoneId.systemDefault()
    val month = YearMonth.now(zone)
    val monthCount = records.count {
        YearMonth.from(java.time.Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalDate()) == month
    }
    if (records.size < 2) return BrushStats(monthCount, null)
    val days = records
        .map { java.time.Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalDate() }
        .sorted()
    val gaps = days.zipWithNext { a, b -> java.time.temporal.ChronoUnit.DAYS.between(a, b).toDouble() }
    val avg = gaps.filter { it >= 0 }.average().takeIf { !it.isNaN() }
    return BrushStats(monthCount, avg)
}

@Composable
private fun StatusPill(text: String, highlight: Boolean) {
    val cs = MaterialTheme.colorScheme
    val style = recordStyle(RecordType.BRUSH)
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (highlight) style.bg else cs.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = if (highlight) style.fg else cs.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun StatDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(28.dp)
            .background(MaterialTheme.colorScheme.outline),
    )
}

@Composable
private fun HourStepper(hour: Int, onChange: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        RoundIconButton(
            iconRes = R.drawable.ic_ms_remove,
            onClick = { if (hour > 0) onChange(hour - 1) },
            size = 32.dp,
            iconSize = 16.dp,
            tint = if (hour > 0) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.35f),
            contentDescription = "提前一小时",
        )
        Text(
            text = "%02d:00".format(hour),
            style = MaterialTheme.typography.bodyLarge,
            color = cs.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        RoundIconButton(
            iconRes = R.drawable.ic_ms_add,
            onClick = { if (hour < 23) onChange(hour + 1) },
            size = 32.dp,
            iconSize = 16.dp,
            tint = if (hour < 23) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.35f),
            contentDescription = "推迟一小时",
        )
    }
}
