package com.xiaofu.daily.update

import com.xiaofu.daily.ui.update.formatSize
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePipelineTest {

    private fun sampleManifest(
        versionCode: Long = 40L,
        minSdk: Int = 28,
        apkUrl: String = "https://github.com/heng0426/FuJi/releases/download/v1.6.0/xiaofu.apk",
        mirrors: List<String> = emptyList(),
        apiAssetUrl: String? = null,
    ) = UpdateManifest(
        versionCode = versionCode,
        versionName = "1.6.0",
        apkUrl = apkUrl,
        sha256 = "a".repeat(64),
        sizeBytes = 4L * 1024L * 1024L,
        minSdk = minSdk,
        changelog = listOf("test"),
        mirrors = mirrors,
        publishedAt = "2026-12-19",
        apiAssetUrl = apiAssetUrl,
    )

    @Test
    fun downloadUrlsPrioritizesApiAndDeduplicates() {
        val m = sampleManifest(
            apkUrl = "https://example.com/a.apk",
            mirrors = listOf("https://example.com/a.apk", "https://mirror.example.com/a.apk", ""),
            apiAssetUrl = "https://api.github.com/repos/heng0426/FuJi/releases/assets/1",
        )
        assertEquals(
            listOf(
                "https://api.github.com/repos/heng0426/FuJi/releases/assets/1",
                "https://example.com/a.apk",
                "https://mirror.example.com/a.apk",
            ),
            m.downloadUrls(),
        )
    }

    @Test
    fun channelOrderPrefersLastWorkingChannel() {
        assertEquals(
            listOf(UpdateStore.CHANNEL_API, UpdateStore.CHANNEL_DIRECT),
            UpdateChecker.channelOrder(UpdateStore.CHANNEL_API),
        )
        assertEquals(
            listOf(UpdateStore.CHANNEL_DIRECT, UpdateStore.CHANNEL_API),
            UpdateChecker.channelOrder(UpdateStore.CHANNEL_DIRECT),
        )
    }

    @Test
    fun readBoundedUtf8AcceptsExactLimitAndRejectsOverflow() {
        val exact = ByteArrayInputStream("abcde".toByteArray(Charsets.UTF_8))
        assertEquals("abcde", UpdateChecker.readBoundedUtf8(exact, 5))

        val overflow = ByteArrayInputStream("abcdef".toByteArray(Charsets.UTF_8))
        val failed = runCatching { UpdateChecker.readBoundedUtf8(overflow, 5) }
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull() is UpdateException)
    }

    @Test
    fun contentRangeValidationMatchesResumeOffset() {
        assertTrue(ApkDownloader.isValidContentRange("bytes 100-999/1000", 100L))
        assertTrue(ApkDownloader.isValidContentRange("bytes 100-999/*", 100L))
        assertFalse(ApkDownloader.isValidContentRange("bytes 0-999/1000", 100L))
        assertFalse(ApkDownloader.isValidContentRange("items 100-999/1000", 100L))
        assertFalse(ApkDownloader.isValidContentRange(null, 100L))
    }

    @Test
    fun requiredSpaceShrinksWithResumeOffset() {
        val total = 10L * 1024L * 1024L
        val fresh = ApkDownloader.requiredSpaceBytes(total, 0L)
        val resumed = ApkDownloader.requiredSpaceBytes(total, 8L * 1024L * 1024L)
        assertEquals(26L * 1024L * 1024L, fresh)
        assertEquals(18L * 1024L * 1024L, resumed)
    }

    @Test
    fun evaluateManifestDistinguishesUpToDateIncompatibleAndAvailable() {
        assertEquals(
            UpdateRepository.CheckResult.UpToDate,
            UpdateRepository.evaluateManifest(sampleManifest(versionCode = 40L), 40L, 34),
        )
        val incompat = UpdateRepository.evaluateManifest(sampleManifest(versionCode = 41L, minSdk = 35), 40L, 34)
        assertTrue(incompat is UpdateRepository.CheckResult.Incompatible)
        val avail = UpdateRepository.evaluateManifest(sampleManifest(versionCode = 41L, minSdk = 28), 40L, 34)
        assertTrue(avail is UpdateRepository.CheckResult.Available)
    }

    @Test
    fun partMetaBindsShaAndSize() {
        val m = sampleManifest()
        assertEquals("${m.sha256}:${m.sizeBytes}", ApkDownloader.partMetaOf(m))
    }

    @Test
    fun formatSizeHandlesZeroAndPositiveBytes() {
        assertEquals("未知大小", formatSize(0L))
        assertEquals("4.0 MB", formatSize(4L * 1024L * 1024L))
    }
}
