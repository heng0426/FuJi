package com.xiaofu.daily.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * 每日静默检查：只在发现未跳过且未提醒过的新版本时发通知，失败不打扰用户。
 * 检测到已是最新时同步清理旧清单并撤销残留通知（兼容通过 adb 或文件管理器升级的场景）。
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!UpdateStore.notifyEnabled(context)) return Result.success()

        return try {
            val result = UpdateRepository(context).check()
            UpdateStore.markChecked(context)
            when (result) {
                is UpdateRepository.CheckResult.UpToDate -> {
                    UpdateStore.clearKnown(context)
                    UpdateStore.clearLastNotifiedVersion(context)
                    UpdateNotifier.cancel(context)
                }

                is UpdateRepository.CheckResult.Incompatible -> {
                    UpdateStore.clearKnown(context)
                    UpdateNotifier.cancel(context)
                }

                is UpdateRepository.CheckResult.Available -> {
                    val manifest = result.manifest
                    UpdateStore.saveKnownManifest(context, manifest)
                    val skipped = UpdateStore.skippedVersion(context)
                    val lastNotified = UpdateStore.lastNotifiedVersion(context)
                    if (manifest.versionCode != skipped && manifest.versionCode != lastNotified) {
                        UpdateStore.setLastNotifiedVersion(context, manifest.versionCode)
                        UpdateNotifier.notifyAvailable(context, manifest)
                    }
                }
            }
            Result.success()
        } catch (_: Throwable) {
            // 网络抖动重试一次即可，避免离线状态下反复唤醒
            if (runAttemptCount < 1) Result.retry() else Result.success()
        }
    }
}
