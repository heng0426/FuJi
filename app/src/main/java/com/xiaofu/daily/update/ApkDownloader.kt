package com.xiaofu.daily.update

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 下载安装包到缓存目录；支持可取消、HTTP Range 断点续传与多源回落。
 *
 * 临时文件 `.part` 与 `.part.meta`（`sha256:sizeBytes`）成对保存：
 * - 网络中断或用户取消时保留，下次重试从断点继续；
 * - 清单版本/哈希变化时丢弃旧分片，绝不跨版本拼接。
 */
class ApkDownloader(private val context: Context) {

    suspend fun download(
        manifest: UpdateManifest,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = UpdateConfig.cacheDir(context).apply { mkdirs() }
        val target = ApkInstaller.cachedApkFile(context)
        val part = ApkInstaller.partApkFile(context)
        val meta = ApkInstaller.partMetaFile(context)

        // 只清理无关的残留文件，保留当前目标对应的 .part 分片
        val keepNames = setOf(target.name, part.name, meta.name)
        dir.listFiles()?.forEach { if (it.name !in keepNames) it.delete() }

        val expectedMeta = partMetaOf(manifest)
        val metaMatches = meta.isFile && runCatching { meta.readText(Charsets.UTF_8).trim() }.getOrNull() == expectedMeta
        if (!metaMatches || part.length() >= manifest.sizeBytes) {
            clearPart(part, meta)
        }

        val resumeOffset = if (part.isFile && part.length() in 1 until manifest.sizeBytes) {
            part.length()
        } else {
            0L
        }
        val neededBytes = requiredSpaceBytes(manifest.sizeBytes, resumeOffset)
        if (dir.usableSpace < neededBytes) {
            val needMb = (neededBytes / 1024L / 1024L).coerceAtLeast(1L)
            throw UpdateException("存储空间不足，至少需要约 $needMb MB 可用空间")
        }

        var lastError: Throwable? = null
        for (url in manifest.downloadUrls()) {
            try {
                downloadOne(url, target, part, meta, expectedMeta, manifest.sizeBytes, onProgress)
                return@withContext target
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                coroutineContext.ensureActive()
            }
        }
        throw UpdateException(
            lastError?.message ?: "下载失败，请稍后重试",
            lastError,
        )
    }

    private suspend fun downloadOne(
        url: String,
        target: File,
        part: File,
        meta: File,
        expectedMeta: String,
        expectedSize: Long,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit,
        allowRangeResetRetry: Boolean = true,
    ) {
        val currentMetaMatches = meta.isFile && runCatching { meta.readText(Charsets.UTF_8).trim() }.getOrNull() == expectedMeta
        val resumeOffset = if (currentMetaMatches && part.isFile && part.length() in 1 until expectedSize) {
            part.length()
        } else {
            0L
        }

        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("User-Agent", "XiaoFuDaily-Android")
            if (resumeOffset > 0L) {
                setRequestProperty("Range", "bytes=$resumeOffset-")
            }
        }
        try {
            val code = connection.responseCode
            if (code == 416 && resumeOffset > 0L && allowRangeResetRetry) {
                clearPart(part, meta)
                connection.disconnect()
                downloadOne(url, target, part, meta, expectedMeta, expectedSize, onProgress, allowRangeResetRetry = false)
                return
            }
            if (code == 403 && url.contains("api.github.com")) {
                throw UpdateException("下载过于频繁，请稍后重试")
            }
            if (code !in 200..299) throw UpdateException("下载失败（HTTP $code）")

            val append = if (code == 206 && resumeOffset > 0L) {
                if (isValidContentRange(connection.getHeaderField("Content-Range"), resumeOffset)) {
                    true
                } else {
                    if (allowRangeResetRetry) {
                        clearPart(part, meta)
                        connection.disconnect()
                        downloadOne(url, target, part, meta, expectedMeta, expectedSize, onProgress, allowRangeResetRetry = false)
                        return
                    }
                    throw UpdateException("断点续传响应异常，请重试")
                }
            } else {
                false
            }

            if (!append) clearPart(part, meta)
            meta.writeText(expectedMeta, Charsets.UTF_8)

            var written = if (append) resumeOffset else 0L
            var lastPercent = -1
            var lastUiTick = 0L
            if (written > 0L) {
                val initPct = ((written * 100L) / expectedSize).toInt().coerceIn(0, 100)
                lastPercent = initPct
                onProgress(initPct, written, expectedSize)
            }

            connection.inputStream.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        written += read
                        if (written > expectedSize) {
                            clearPart(part, meta)
                            throw UpdateException("下载文件超出预期大小，已中止")
                        }
                        output.write(buffer, 0, read)
                        val percent = ((written * 100L) / expectedSize).toInt().coerceIn(0, 100)
                        val now = System.currentTimeMillis()
                        if (percent != lastPercent && (percent == 100 || now - lastUiTick >= 80L)) {
                            lastPercent = percent
                            lastUiTick = now
                            onProgress(percent, written, expectedSize)
                        }
                    }
                    output.flush()
                }
            }

            if (part.length() != expectedSize) {
                clearPart(part, meta)
                throw UpdateException("下载不完整，请重试")
            }
            target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            meta.delete()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw UpdateException("下载中断，请检查网络", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun clearPart(part: File, meta: File) {
        part.delete()
        meta.delete()
    }

    companion object {
        internal fun partMetaOf(manifest: UpdateManifest): String =
            "${manifest.sha256}:${manifest.sizeBytes}"

        internal fun requiredSpaceBytes(expectedSize: Long, resumeOffset: Long): Long =
            (expectedSize - resumeOffset).coerceAtLeast(0L) + 16L * 1024L * 1024L

        internal fun isValidContentRange(header: String?, expectedStart: Long): Boolean {
            if (header.isNullOrBlank()) return false
            val match = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
                .matchEntire(header.trim()) ?: return false
            val start = match.groupValues[1].toLongOrNull() ?: return false
            return start == expectedStart
        }
    }
}
