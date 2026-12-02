package com.xiaofu.daily.data.backup

import android.content.Context

/**
 * 备份操作的最近时间，用于「我的」页展示「上次导出 / 上次恢复」。
 *
 * 用 SharedPreferences 而不进 settings 表：这是本机操作痕迹，
 * 不该随备份导出到另一台设备，也不参与数据恢复。
 */
object BackupHistory {

    private const val FILE = "backup_history"
    private const val KEY_LAST_EXPORT = "last_export_at"
    private const val KEY_LAST_RESTORE = "last_restore_at"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun lastExportAt(context: Context): Long = prefs(context).getLong(KEY_LAST_EXPORT, 0L)

    fun lastRestoreAt(context: Context): Long = prefs(context).getLong(KEY_LAST_RESTORE, 0L)

    fun markExport(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_EXPORT, at).apply()
    }

    fun markRestore(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_RESTORE, at).apply()
    }
}
