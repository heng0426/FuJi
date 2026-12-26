package com.xiaofu.daily.ui.more

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.xiaofu.daily.R
import com.xiaofu.daily.data.local.model.QuickAction
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.ui.components.RoundIconButton
import com.xiaofu.daily.ui.components.TypeIcon
import com.xiaofu.daily.ui.components.roundedRowClickable
import com.xiaofu.daily.ui.theme.RecordStyle
import com.xiaofu.daily.ui.theme.SnackStyle
import com.xiaofu.daily.ui.theme.recordStyle
import com.xiaofu.daily.ui.today.TodayViewModel

/** 首页前 3 格与「更多」页共用的动作元数据（单源定义，避免文案/图标分叉） */
internal data class QuickActionMeta(
    val title: String,
    val subtitle: String,
    val style: RecordStyle,
)

@Composable
internal fun quickActionMeta(action: QuickAction): QuickActionMeta = when (action) {
    QuickAction.WATER -> QuickActionMeta("喝水", "直接填量，或用水瓶 / 水碗差值", recordStyle(RecordType.WATER))
    QuickAction.BRUSH -> QuickActionMeta("刷牙", "口腔清洁打卡、配合度与照片", recordStyle(RecordType.BRUSH))
    QuickAction.SNACK -> QuickActionMeta("加餐", "冻干 / 罐头 / 猫条等，按类记忆", SnackStyle)
    QuickAction.MAIN_FOOD -> QuickActionMeta("喂食", "主粮份数，默认带上上次填写", recordStyle(RecordType.FOOD))
    QuickAction.WEIGHT -> QuickActionMeta("体重", "按需记录，查看趋势与照片", recordStyle(RecordType.WEIGHT))
    QuickAction.DEWORM -> QuickActionMeta("驱虫", "内驱 / 外驱，自动推算下次到期", recordStyle(RecordType.DEWORM))
    QuickAction.VACCINE -> QuickActionMeta("疫苗", "接种记录与下次接种提醒", recordStyle(RecordType.VACCINE))
    QuickAction.VET -> QuickActionMeta("就诊", "医院、诊断、费用与照片", recordStyle(RecordType.VET))
    QuickAction.ANOMALY -> QuickActionMeta("异常", "呕吐、腹泻等异常情况与照片", recordStyle(RecordType.ANOMALY))
}

private sealed interface MoreListRow {
    val key: String

    data class Header(override val key: String, val title: String) : MoreListRow
    data class ActionRow(val action: QuickAction, val pinnedIndex: Int?) : MoreListRow {
        override val key: String get() = action.name
    }
}

/**
 * 全屏「更多」记录页：
 * 收纳 9 项常规记录，分为「首页快捷（前 3 项）」与「其他记录」两区。
 * 长按任一行可纵向跨区拖动排序，松手落库并即时同步到首页前 3 个快捷块。
 */
@Composable
fun MoreScreen(
    vm: TodayViewModel,
    onBack: () -> Unit,
    onOpenAction: (QuickAction) -> Unit,
    onOpenBrush: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val persistedOrder by vm.quickActions.collectAsState()
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current

    var localOrder by remember { mutableStateOf(persistedOrder) }
    var draggingAction by remember { mutableStateOf<QuickAction?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var movedDuringDrag by remember { mutableStateOf(false) }

    // 仅在未拖拽时与数据库顺序对齐，避免拖拽过程中被异步写入打断
    LaunchedEffect(persistedOrder, draggingAction) {
        if (draggingAction == null) {
            localOrder = persistedOrder
        }
    }

    val latestOrder by rememberUpdatedState(localOrder)

    // 单一扁平列表包含两个分组头与 9 个动作行，使跨分组拖拽与 animateItem 让位丝滑连续
    val rows = remember(localOrder) {
        buildList {
            add(MoreListRow.Header("header_pinned", "首页快捷 · 前 3 项"))
            localOrder.take(3).forEachIndexed { idx, action ->
                add(MoreListRow.ActionRow(action, pinnedIndex = idx))
            }
            add(MoreListRow.Header("header_other", "其他记录"))
            localOrder.drop(3).forEach { action ->
                add(MoreListRow.ActionRow(action, pinnedIndex = null))
            }
        }
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(R.drawable.ic_ms_arrow_back, onBack, contentDescription = "返回")
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    "更多",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onBackground,
                )
                Text(
                    "长按拖动调整顺序，前 3 项固定显示在首页",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items = rows, key = { it.key }) { row ->
                when (row) {
                    is MoreListRow.Header -> {
                        Text(
                            text = row.title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .animateItem()
                                .padding(
                                    top = if (row.key == "header_other") 8.dp else 2.dp,
                                    bottom = 2.dp,
                                    start = 2.dp,
                                ),
                        )
                    }

                    is MoreListRow.ActionRow -> {
                        val action = row.action
                        val isDragging = draggingAction == action
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isDragging) Modifier else Modifier.animateItem())
                                .zIndex(if (isDragging) 2f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                }
                                .pointerInput(action) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            draggingAction = action
                                            dragOffsetY = 0f
                                            movedDuringDrag = false
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragOffsetY += amount.y
                                            val current = latestOrder
                                            val currentIdx = current.indexOf(action)
                                            if (currentIdx < 0) return@detectDragGesturesAfterLongPress
                                            val visible = listState.layoutInfo.visibleItemsInfo
                                            val draggedInfo = visible.firstOrNull { it.key == action.name }
                                                ?: return@detectDragGesturesAfterLongPress
                                            val draggedCenter = draggedInfo.offset + draggedInfo.size / 2f + dragOffsetY

                                            val neighborIdx = when {
                                                dragOffsetY > 0f && currentIdx < current.lastIndex -> currentIdx + 1
                                                dragOffsetY < 0f && currentIdx > 0 -> currentIdx - 1
                                                else -> -1
                                            }
                                            if (neighborIdx >= 0) {
                                                val neighborAction = current[neighborIdx]
                                                val neighborInfo = visible.firstOrNull { it.key == neighborAction.name }
                                                if (neighborInfo != null) {
                                                    val neighborCenter = neighborInfo.offset + neighborInfo.size / 2f
                                                    val crossed = if (neighborIdx > currentIdx) {
                                                        draggedCenter > neighborCenter
                                                    } else {
                                                        draggedCenter < neighborCenter
                                                    }
                                                    if (crossed) {
                                                        val updated = current.toMutableList()
                                                        updated.removeAt(currentIdx)
                                                        updated.add(neighborIdx, action)
                                                        localOrder = updated
                                                        movedDuringDrag = true
                                                        // 用实际槽位偏移差补偿，跨过分组头也无跳动
                                                        dragOffsetY -= (neighborInfo.offset - draggedInfo.offset).toFloat()
                                                    }
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            val finalOrder = latestOrder
                                            val shouldSave = movedDuringDrag
                                            draggingAction = null
                                            dragOffsetY = 0f
                                            movedDuringDrag = false
                                            if (shouldSave) vm.saveQuickActionOrder(finalOrder)
                                        },
                                        onDragCancel = {
                                            val finalOrder = latestOrder
                                            val shouldSave = movedDuringDrag
                                            draggingAction = null
                                            dragOffsetY = 0f
                                            movedDuringDrag = false
                                            if (shouldSave) vm.saveQuickActionOrder(finalOrder)
                                        },
                                    )
                                },
                        ) {
                            MoreActionCard(
                                action = action,
                                pinnedIndex = row.pinnedIndex,
                                dragging = isDragging,
                                onClick = { if (draggingAction == null) onOpenAction(action) },
                                onOpenBrushSettings = if (action == QuickAction.BRUSH) onOpenBrush else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreActionCard(
    action: QuickAction,
    pinnedIndex: Int?,
    dragging: Boolean,
    onClick: () -> Unit,
    onOpenBrushSettings: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val meta = quickActionMeta(action)
    val shape = RoundedCornerShape(16.dp)
    val borderColor = when {
        dragging -> cs.primary
        pinnedIndex == 0 -> cs.primary.copy(alpha = 0.45f)
        else -> cs.outline
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (dragging) {
                    Modifier.shadow(10.dp, shape, clip = false)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(cs.surface)
            .border(if (dragging) 1.5.dp else 1.dp, borderColor, shape)
            .roundedRowClickable(onClick = onClick, shape = shape)
            .padding(start = 12.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TypeIcon(meta.style.iconRes, meta.style.fg, meta.style.bg, size = 36.dp, iconSize = 18.dp, radius = 12.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    meta.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                )
                if (pinnedIndex == 0) {
                    Text(
                        "首位",
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(cs.primaryContainer)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                meta.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        if (onOpenBrushSettings != null) {
            RoundIconButton(
                iconRes = R.drawable.ic_ms_settings,
                onClick = onOpenBrushSettings,
                size = 32.dp,
                iconSize = 16.dp,
                tint = cs.onSurfaceVariant,
                contentDescription = "口腔护理设置",
            )
        }
        Icon(
            painterResource(R.drawable.ic_ms_drag_handle),
            contentDescription = "长按拖动排序",
            modifier = Modifier.padding(start = 4.dp, end = 2.dp).size(18.dp),
            tint = if (dragging) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.55f),
        )
    }
}
