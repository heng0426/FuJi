package com.xiaofu.daily.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.xiaofu.daily.R
import com.xiaofu.daily.data.MotionPhotoInfo
import com.xiaofu.daily.data.MotionPhotoParser
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 统一静态图解码：
 * - 基于 Android 9+ 原生 ImageDecoder，自动校正原样保存实况图的 EXIF 旋转方向；
 * - 等比缩放到长边 <= maxSide，避免原图 OOM；
 * - 异常时自动回退到 BitmapFactory 采样解码。
 */
fun decodePhotoBitmap(file: File, maxSide: Int): ImageBitmap? =
    decodeSoftwareBitmap(file, maxSide)?.asImageBitmap()

fun decodePhotoBitmap(context: Context, uri: Uri, maxSide: Int): ImageBitmap? =
    decodeSoftwareBitmap(context, uri, maxSide)?.asImageBitmap()

fun decodeSoftwareBitmap(file: File, maxSide: Int): Bitmap? {
    if (!file.isFile) return null
    val decoded = runCatching {
        val source = ImageDecoder.createSource(file)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            applyMaxSide(decoder, info.size.width, info.size.height, maxSide)
        }
    }.getOrNull()
    if (decoded != null) return decoded

    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

fun decodeSoftwareBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
    val decoded = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            applyMaxSide(decoder, info.size.width, info.size.height, maxSide)
        }
    }.getOrNull()
    if (decoded != null) return decoded

    return runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.getOrNull()
}

private fun applyMaxSide(decoder: ImageDecoder, width: Int, height: Int, maxSide: Int) {
    val longSide = max(width, height)
    if (longSide > maxSide && width > 0 && height > 0) {
        val ratio = maxSide.toFloat() / longSide
        decoder.setTargetSize(
            (width * ratio).roundToInt().coerceAtLeast(1),
            (height * ratio).roundToInt().coerceAtLeast(1),
        )
    }
}

private fun computeSampleSize(width: Int, height: Int, maxSide: Int): Int {
    var sample = 1
    while (width / sample > maxSide || height / sample > maxSide) {
        sample *= 2
    }
    return sample
}

/** 实况图检测结果内存缓存：避免列表滚动时重复读盘 */
object MotionPhotoCache {
    private data class Entry(val info: MotionPhotoInfo?)

    private const val MAX_ENTRIES = 512
    private val cache = ConcurrentHashMap<String, Entry>()

    fun inspect(file: File): MotionPhotoInfo? {
        if (!file.isFile) return null
        val key = "${file.path}:${file.length()}:${file.lastModified()}"
        cache[key]?.let { return it.info }
        val parsed = MotionPhotoParser.parse(file)
        if (cache.size >= MAX_ENTRIES) cache.clear()
        cache[key] = Entry(parsed)
        return parsed
    }

    fun isMotionPhoto(file: File): Boolean = inspect(file) != null

    /** 检测未落盘的相册 Uri 是否为实况图（通过临时缓存文件或直接文件描述符探测） */
    fun isMotionPhoto(context: Context, uri: Uri): Boolean {
        val dir = File(context.cacheDir, "motion_probe").apply { mkdirs() }
        val tmp = File(dir, "u_${uri.toString().hashCode()}.jpg")
        val key = "uri:$uri"
        cache[key]?.let { return it.info != null }
        val info = runCatching {
            val resolver = context.contentResolver
            // 先尝试零拷贝校验：仅当文件未超过上限时探测
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val len = afd.length
                if (len > MotionPhotoParser.MAX_MOTION_PHOTO_BYTES) return@runCatching null
            }
            resolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MotionPhotoParser.MAX_MOTION_PHOTO_BYTES) return@runCatching null
                        out.write(buf, 0, n)
                    }
                }
            } ?: return@runCatching null
            MotionPhotoParser.parse(tmp)
        }.getOrNull()
        tmp.delete()
        if (cache.size >= MAX_ENTRIES) cache.clear()
        cache[key] = Entry(info)
        return info != null
    }
}

/** 缩略图角落极简实况圆点徽章（不占文字空间，识别直观） */
@Composable
fun MotionPhotoBadge(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val boxSize = if (compact) 16.dp else 20.dp
    val iconSize = if (compact) 12.dp else 14.dp
    Box(
        modifier = modifier
            .size(boxSize)
            .clip(CircleShape)
            .background(Color(0x88000000)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_ms_motion_photo),
            contentDescription = "实况照片",
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}
