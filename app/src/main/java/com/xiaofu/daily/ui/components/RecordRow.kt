package com.xiaofu.daily.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.R
import com.xiaofu.daily.ui.format.Fmt
import com.xiaofu.daily.ui.theme.LocalAppDarkTheme
import com.xiaofu.daily.ui.today.recordDisplay
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 记录行（今日 / 日历 / 记录三页共用）；碎碎念支持最多 2 行想法 + 下方最多 4 张缩略图预览 */
@Composable
fun RecordRow(
    record: RecordEntity,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    /** 右侧改为两行：完整日期（年/月/日）+ 时间，用于跨天列表（口腔护理历史） */
    trailingDateTime: Boolean = false,
    /** 碎碎念缩略图文件列表（由外层批量加载，避免列表逐行查库） */
    photoFiles: List<File> = emptyList(),
    /** 非多选态下点击缩略图直达全屏预览 */
    onPhotoClick: ((Int) -> Unit)? = null,
) {
    val display = recordDisplay(record)
    val cs = MaterialTheme.colorScheme
    val isMoment = record.type == RecordType.MOMENT
    val hasMomentBody = isMoment && (display.subtitle != null || photoFiles.isNotEmpty())
    Column(Modifier.fillMaxWidth()) {
        if (showDivider) {
            Box(Modifier.padding(horizontal = 8.dp)) { DashedDivider() }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .background(
                    if (selected) cs.primaryContainer.copy(alpha = 0.55f) else Color.Transparent,
                    RoundedCornerShape(12.dp),
                )
                .roundedRowClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = if (hasMomentBody) Alignment.Top else Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .padding(top = if (hasMomentBody) 8.dp else 0.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(if (selected) cs.primary else Color.Transparent)
                        .border(1.5.dp, if (selected) cs.primary else cs.outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            painterResource(R.drawable.ic_ms_check),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = cs.onPrimary,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            TypeIcon(display.iconRes, display.fg, display.bg)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = buildAnnotatedString {
                            append(display.title)
                            if (display.value.isNotBlank()) {
                                append(" ")
                                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(display.value) }
                            }
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (trailingDateTime) {
                        Column(
                            modifier = Modifier.padding(start = 8.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            Text(
                                Fmt.monthDayOf(record.occurredAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                Fmt.time(record.occurredAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                    } else {
                        Text(
                            Fmt.time(record.occurredAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
                display.subtitle?.let {
                    Text(
                        it,
                        style = if (isMoment) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelSmall,
                        color = if (isMoment) cs.onSurface.copy(alpha = 0.85f) else cs.onSurfaceVariant,
                        maxLines = if (isMoment) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (isMoment) 4.dp else 2.dp),
                    )
                }
                if (isMoment && photoFiles.isNotEmpty()) {
                    MomentPhotoRow(
                        files = photoFiles,
                        interactive = !selectionMode && onPhotoClick != null,
                        onPhotoClick = { idx -> onPhotoClick?.invoke(idx) },
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** 碎碎念时间线缩略图条：最多展示 4 张，超出在第 4 张叠 +N 提示 */
@Composable
private fun MomentPhotoRow(
    files: List<File>,
    interactive: Boolean,
    onPhotoClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = files.take(4)
    val overflow = (files.size - 4).coerceAtLeast(0)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        shown.forEachIndexed { index, file ->
            MomentInlineThumb(
                file = file,
                overflowCount = if (index == 3) overflow else 0,
                interactive = interactive,
                onClick = { onPhotoClick(index) },
            )
        }
    }
}

@Composable
private fun MomentInlineThumb(
    file: File,
    overflowCount: Int,
    interactive: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file.path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 256 && bounds.outHeight / sample > 256) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    file.path,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(cs.surfaceVariant)
            .border(0.5.dp, cs.outline, RoundedCornerShape(10.dp))
            .then(if (interactive) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap!!,
                contentDescription = "碎碎念照片",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        if (overflowCount > 0) {
            Box(
                Modifier.fillMaxSize().background(Color(0x88000000)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "+$overflowCount",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
fun DayGroupHeader(date: LocalDate, count: Int) {
    Text(
        "${Fmt.dayLabel(date)} · $count 条",
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
fun DashedDivider() {
    val color = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
        )
    }
}

/** 深色下默认涟漪过暗，改用主色提高可见度 */
@Composable
fun appRippleColor(): androidx.compose.ui.graphics.Color {
    val cs = MaterialTheme.colorScheme
    return if (LocalAppDarkTheme.current) cs.primary else cs.onSurface.copy(alpha = 0.10f)
}
