package com.xiaofu.daily.data

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min

/** 实况图片内嵌视频片段在原文件中的字节位置与长度 */
data class MotionPhotoInfo(
    val videoOffset: Long,
    val videoLength: Long,
)

/**
 * 安卓实况图片（Motion Photo）解析器（纯 JDK，零 Android 依赖）。
 *
 * 兼容：
 * 1. Google Motion Photo V2（XMP Container:Directory，小米 HyperOS / Pixel / 三星 / OPPO / vivo / 荣耀主流）
 * 2. Google Motion Photo V1（XMP GCamera:MicroVideoOffset，小米 MIUI / 老机型）
 * 3. 三星老版 MotionPhoto_Data 尾部分隔符
 * 4. 非标准厂商 JPEG 尾部直接拼接 MP4 的兜底检测（严格校验 ftyp + 相邻合法 MP4 Box）
 */
object MotionPhotoParser {

    /** 单张实况原图保留上限，与局域网同步 SyncTransport.MAX_PHOTO_BYTES (25 MB) 严格对齐 */
    const val MAX_MOTION_PHOTO_BYTES = 25L * 1024L * 1024L

    private const val MIN_FILE_BYTES = 1024L
    private const val MIN_VIDEO_BYTES = 4096L
    private const val MAX_HEADER_SCAN_BYTES = 512 * 1024L
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val SAMSUNG_MARKER = "MotionPhoto_Data"

    private val VALID_FTYP_BRANDS = setOf(
        "mp42", "mp41", "isom", "iso2", "iso5", "iso6",
        "avc1", "hvc1", "hev1", "qt  ", "M4V ", "M4A ",
        "3gp4", "3gp5", "3gp6", "3g2a", "mp71", "MSNV",
    )

    private val VALID_NEXT_BOXES = setOf(
        "moov", "mdat", "free", "wide", "skip", "meta",
        "uuid", "pnot", "pdin", "styp", "edts",
    )

    fun parse(file: File): MotionPhotoInfo? {
        if (!file.isFile) return null
        val fileSize = file.length()
        if (fileSize < MIN_FILE_BYTES) return null

        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (!isJpegHeader(raf)) return@use null

                // 阶段 1：读取 JPEG 头部 APP1 XMP 段，按标准元数据直接定位并校验 ftyp
                val xmp = extractXmp(raf, fileSize)
                if (xmp != null) {
                    val candidates = parseXmpCandidates(xmp, fileSize)
                    for (candidate in candidates) {
                        val verified = findValidMp4Start(
                            raf = raf,
                            fileSize = fileSize,
                            approxOffset = candidate.videoOffset,
                            window = 128L,
                        )
                        if (verified != null) {
                            val maxLen = fileSize - verified
                            val len = candidate.videoLength.coerceIn(MIN_VIDEO_BYTES, maxLen)
                            return@use MotionPhotoInfo(videoOffset = verified, videoLength = len)
                        }
                    }
                }

                // 普通静态 JPEG 以 FF D9 结尾，快速短路退出，避免扫描像素数据
                if (endsWithJpegEoi(raf, fileSize)) return@use null

                // 阶段 2：兜底扫描尾部（三星 MotionPhoto_Data 或非标准厂商尾拼 MP4）
                scanTrailingMp4(raf, fileSize)
            }
        }.getOrNull()
    }

    /** 解析 XMP 字符串中的实况视频偏移候选（纯字符串解析，方便单测直接覆盖厂商变体） */
    internal fun parseXmpCandidates(xmp: String, fileSize: Long): List<MotionPhotoInfo> {
        val result = ArrayList<MotionPhotoInfo>(4)

        // 1. Google Motion Photo V2：Container:Directory 项列表
        val items = parseDirectoryItems(xmp)
        if (items.isNotEmpty()) {
            val videoIdx = items.indexOfFirst { item ->
                item.length >= MIN_VIDEO_BYTES && (
                    item.mime.startsWith("video/", ignoreCase = true) ||
                        item.semantic.equals("MotionPhoto", ignoreCase = true) ||
                        item.semantic.equals("Video", ignoreCase = true)
                    )
            }
            if (videoIdx >= 0) {
                val videoItem = items[videoIdx]
                var trailingAfterVideo = 0L
                for (i in (videoIdx + 1) until items.size) {
                    trailingAfterVideo += items[i].length + items[i].padding
                }
                val baseOffset = fileSize - videoItem.length - trailingAfterVideo
                if (baseOffset in 512L until fileSize) {
                    result += MotionPhotoInfo(baseOffset, videoItem.length)
                }
                if (videoItem.padding > 0L) {
                    val paddedOffset = baseOffset - videoItem.padding
                    if (paddedOffset in 512L until fileSize) {
                        result += MotionPhotoInfo(paddedOffset, videoItem.length)
                    }
                }
            }
        }

        // 2. Google Motion Photo V1：MicroVideoOffset（任意命名空间前缀）
        val microOffset = extractNumericTagOrAttr(xmp, "MicroVideoOffset")
        if (microOffset != null && microOffset in MIN_VIDEO_BYTES until fileSize) {
            val start = fileSize - microOffset
            if (start >= 512L) {
                result += MotionPhotoInfo(start, microOffset)
            }
        }

        return result
    }

    private data class DirectoryItem(
        val mime: String,
        val semantic: String,
        val length: Long,
        val padding: Long,
    )

    /** 提取 Container:Directory 里的所有 Item，兼容自闭合属性与嵌套子元素两种 XML 写法 */
    private fun parseDirectoryItems(xmp: String): List<DirectoryItem> {
        val dirStart = xmp.indexOf("Directory", ignoreCase = false)
        if (dirStart < 0) return emptyList()
        val slice = xmp.substring(dirStart)

        val blocks = ArrayList<String>()
        // 优先拆 <rdf:li ...> ... </rdf:li> 或自闭合 <rdf:li .../>
        val liRegex = Regex("""<rdf:li\b[^>]*/>|<rdf:li\b[^>]*>[\s\S]*?</rdf:li>""")
        for (m in liRegex.findAll(slice)) {
            blocks += m.value
        }
        // 兼容不包在 rdf:li 里的裸 <Container:Item .../>
        if (blocks.isEmpty()) {
            val itemRegex = Regex("""<[A-Za-z0-9_:-]*Item\b[^>]*/>|<[A-Za-z0-9_:-]*Item\b[^>]*>[\s\S]*?</[A-Za-z0-9_:-]*Item>""")
            for (m in itemRegex.findAll(slice)) {
                blocks += m.value
            }
        }
        return blocks.mapNotNull { block ->
            val mime = extractStringTagOrAttr(block, "Mime").orEmpty()
            val semantic = extractStringTagOrAttr(block, "Semantic").orEmpty()
            val length = extractNumericTagOrAttr(block, "Length") ?: 0L
            val padding = extractNumericTagOrAttr(block, "Padding") ?: 0L
            if (mime.isEmpty() && semantic.isEmpty() && length == 0L) {
                null
            } else {
                DirectoryItem(mime = mime, semantic = semantic, length = length, padding = padding)
            }
        }
    }

    private fun extractStringTagOrAttr(xml: String, localName: String): String? {
        val attr = Regex("""(?:[A-Za-z0-9_-]+:)?$localName\s*=\s*"([^"]*)"""").find(xml)
        if (attr != null) return attr.groupValues[1].trim()
        val elem = Regex("""<(?:[A-Za-z0-9_-]+:)?$localName\b[^>]*>([^<]*)</(?:[A-Za-z0-9_-]+:)?$localName>""").find(xml)
        return elem?.groupValues?.get(1)?.trim()
    }

    private fun extractNumericTagOrAttr(xml: String, localName: String): Long? =
        extractStringTagOrAttr(xml, localName)?.toLongOrNull()

    private fun isJpegHeader(raf: RandomAccessFile): Boolean {
        raf.seek(0L)
        return raf.read() == 0xFF && raf.read() == 0xD8
    }

    private fun endsWithJpegEoi(raf: RandomAccessFile, fileSize: Long): Boolean {
        val tailLen = min(16L, fileSize).toInt()
        val buf = ByteArray(tailLen)
        raf.seek(fileSize - tailLen)
        raf.readFully(buf)
        var end = tailLen - 1
        while (end >= 1 && buf[end].toInt() == 0) end--
        return end >= 1 &&
            (buf[end - 1].toInt() and 0xFF) == 0xFF &&
            (buf[end].toInt() and 0xFF) == 0xD9
    }

    /** 沿 JPEG Marker 链提取所有 APP1 XMP 文本，遇到 SOS (0xFFDA) 立即停止 */
    private fun extractXmp(raf: RandomAccessFile, fileSize: Long): String? {
        val limit = min(fileSize, MAX_HEADER_SCAN_BYTES)
        raf.seek(2L)
        val xmpParts = ArrayList<String>(2)

        while (raf.filePointer + 4 <= limit) {
            var b = raf.read()
            if (b != 0xFF) break
            while (b == 0xFF && raf.filePointer < limit) {
                b = raf.read()
            }
            if (b < 0 || b == 0xD9 || b == 0xDA) break // EOI 或 SOS，后续为压缩像素流
            if (b in 0xD0..0xD7 || b == 0x01) continue // 独立无长度 marker

            val segLen = ((raf.read() and 0xFF) shl 8) or (raf.read() and 0xFF)
            if (segLen < 2) break
            val payloadLen = segLen - 2
            val payloadStart = raf.filePointer
            if (payloadStart + payloadLen > fileSize) break

            if (b == 0xE1 && payloadLen > XMP_HEADER.length) {
                val headerBytes = ByteArray(XMP_HEADER.length)
                raf.readFully(headerBytes)
                val headerStr = String(headerBytes, Charsets.ISO_8859_1)
                if (headerStr == XMP_HEADER) {
                    val xmlBytes = ByteArray(payloadLen - XMP_HEADER.length)
                    raf.readFully(xmlBytes)
                    xmpParts += String(xmlBytes, Charsets.UTF_8)
                }
            }
            raf.seek(payloadStart + payloadLen)
        }

        return if (xmpParts.isEmpty()) null else xmpParts.joinToString("\n")
    }

    /** 在 approxOffset 附近小窗口内寻找并校验合法 MP4 ftyp 起始位置 */
    private fun findValidMp4Start(
        raf: RandomAccessFile,
        fileSize: Long,
        approxOffset: Long,
        window: Long,
    ): Long? {
        if (isValidMp4Start(raf, fileSize, approxOffset)) return approxOffset

        val start = max(512L, approxOffset - window)
        val end = min(fileSize - 16L, approxOffset + window)
        if (end <= start) return null

        val len = (end - start + 16L).coerceAtMost(fileSize - start).toInt()
        val buf = ByteArray(len)
        raf.seek(start)
        raf.readFully(buf)

        var idx = 4
        while (idx <= buf.size - 12) {
            if (buf[idx] == 'f'.code.toByte() &&
                buf[idx + 1] == 't'.code.toByte() &&
                buf[idx + 2] == 'y'.code.toByte() &&
                buf[idx + 3] == 'p'.code.toByte()
            ) {
                val candidate = start + idx - 4
                if (isValidMp4Start(raf, fileSize, candidate)) return candidate
            }
            idx++
        }
        return null
    }

    /** 校验指定偏移处是否为合法 MP4/QuickTime 容器头：合法 ftyp box + 紧随其后的合法 ISO BMFF box */
    private fun isValidMp4Start(raf: RandomAccessFile, fileSize: Long, offset: Long): Boolean {
        if (offset < 512L || offset + MIN_VIDEO_BYTES > fileSize) return false
        val header = ByteArray(16)
        raf.seek(offset)
        raf.readFully(header)

        val boxSize = readIntBE(header, 0).toLong()
        if (boxSize !in 16L..128L) return false
        if (header[4] != 'f'.code.toByte() ||
            header[5] != 't'.code.toByte() ||
            header[6] != 'y'.code.toByte() ||
            header[7] != 'p'.code.toByte()
        ) return false

        val majorBrand = String(header, 8, 4, Charsets.ISO_8859_1)
        if (majorBrand !in VALID_FTYP_BRANDS) return false

        val nextPos = offset + boxSize
        if (nextPos + 8 > fileSize) return false
        val nextHeader = ByteArray(8)
        raf.seek(nextPos)
        raf.readFully(nextHeader)

        val nextSize = readUIntBE(nextHeader, 0)
        // nextSize == 0 表示持续到文件尾，== 1 表示 64 位扩展大小，>= 8 表示常规 box
        if (nextSize != 0L && nextSize != 1L && nextSize < 8L) return false
        val nextType = String(nextHeader, 4, 4, Charsets.ISO_8859_1)
        return nextType in VALID_NEXT_BOXES
    }

    /** 兜底扫描：支持三星 MotionPhoto_Data 及无标准 XMP 的尾拼 MP4 */
    private fun scanTrailingMp4(raf: RandomAccessFile, fileSize: Long): MotionPhotoInfo? {
        val markerBytes = SAMSUNG_MARKER.toByteArray(Charsets.US_ASCII)
        val chunkSize = 64 * 1024
        val overlap = 32
        val buf = ByteArray(chunkSize + overlap)

        // 按块从头往后扫（遇到合法 ftyp 且其后紧跟合法 box 时命中；取最后一个满足条件的位置可避开缩略图内嵌）
        var pos = 512L
        var lastFound: Long? = null
        while (pos < fileSize - 16L) {
            val toRead = min((chunkSize + overlap).toLong(), fileSize - pos).toInt()
            raf.seek(pos)
            raf.readFully(buf, 0, toRead)

            val limit = toRead - 16
            var i = 0
            while (i <= limit) {
                // 检查三星 MotionPhoto_Data
                if (buf[i] == markerBytes[0] && i + markerBytes.size + 16 <= toRead && matchesBytes(buf, i, markerBytes)) {
                    val afterMarker = pos + i + markerBytes.size
                    val verified = findValidMp4Start(raf, fileSize, afterMarker, window = 64L)
                    if (verified != null) {
                        return MotionPhotoInfo(verified, fileSize - verified)
                    }
                }
                // 检查 MP4 ftyp
                if (i >= 4 &&
                    buf[i] == 'f'.code.toByte() &&
                    buf[i + 1] == 't'.code.toByte() &&
                    buf[i + 2] == 'y'.code.toByte() &&
                    buf[i + 3] == 'p'.code.toByte()
                ) {
                    val candidate = pos + i - 4
                    if (isValidMp4Start(raf, fileSize, candidate)) {
                        lastFound = candidate
                    }
                }
                i++
            }
            pos += chunkSize
        }

        return lastFound?.let { MotionPhotoInfo(it, fileSize - it) }
    }

    private fun matchesBytes(buf: ByteArray, offset: Int, target: ByteArray): Boolean {
        for (j in target.indices) {
            if (buf[offset + j] != target[j]) return false
        }
        return true
    }

    private fun readIntBE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readUIntBE(b: ByteArray, off: Int): Long =
        readIntBE(b, off).toLong() and 0xFFFFFFFFL
}
