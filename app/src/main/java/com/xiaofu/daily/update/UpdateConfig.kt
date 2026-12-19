package com.xiaofu.daily.update

import com.xiaofu.daily.BuildConfig

/**
 * 应用内升级的固定配置。
 *
 * 分发走 GitHub Releases（公开仓库）：仓库名统一来自 `version.properties` 注入的 [BuildConfig.UPDATE_REPO]。
 * 清单主地址用 `releases/latest/download/update.json`（恒定地址，不消耗 API 配额）；
 * 清单内的 `apkUrl` 指向具体版本标签地址，避免检查与下载之间发版造成哈希错配。
 */
object UpdateConfig {

    const val REPO = BuildConfig.UPDATE_REPO
    private const val BASE = "https://github.com/$REPO/releases/latest/download"

    /** 版本清单（固定资源名） */
    const val MANIFEST_URL = "$BASE/update.json"

    /** 清单内缺省 apkUrl 时的兜底地址 */
    const val APK_URL = "$BASE/xiaofu.apk"

    /** GitHub REST API 回落地址 */
    const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    /** 清单本身的备源，按顺序尝试；当前为空，后续可加国内镜像 */
    val MANIFEST_MIRRORS: List<String> = emptyList()

    /** 每日自动检查的时刻（24 小时制），与驱虫提醒的 09:00 错开 */
    const val CHECK_HOUR = 10

    const val CHANNEL_ID = "app_update"
    const val NOTIFICATION_ID = 1002

    const val APK_FILE_NAME = "xiaofu-update.apk"
    const val APK_PART_FILE_NAME = "xiaofu-update.apk.part"
    const val APK_PART_META_NAME = "xiaofu-update.apk.part.meta"
    private const val CACHE_DIR = "update"

    fun cacheDir(context: android.content.Context): java.io.File =
        java.io.File(context.applicationContext.cacheDir, CACHE_DIR)
}
