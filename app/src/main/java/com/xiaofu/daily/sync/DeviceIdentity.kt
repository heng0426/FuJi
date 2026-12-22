package com.xiaofu.daily.sync

import android.content.Context
import android.os.Build
import java.util.UUID

data class DeviceInfo(
    val id: String,
    val name: String,
)

/**
 * 本机同步身份与开关偏好（独立于业务设置，不随 ZIP 备份导出）。
 */
object DeviceIdentity {
    private const val PREFS = "sync_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_AUTO_SYNC = "auto_sync_enabled"
    private const val KEY_WATER_SOURCE_MIGRATED = "water_source_migrated"

    const val MAX_NAME_LENGTH = 12

    @Volatile
    private var cached: DeviceInfo? = null

    fun current(context: Context): DeviceInfo {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var id = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            if (id == null) {
                id = UUID.randomUUID().toString()
                prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            }
            val savedName = prefs.getString(KEY_DEVICE_NAME, null)?.trim()?.takeIf { it.isNotEmpty() }
            val name = savedName ?: defaultDeviceName()
            return DeviceInfo(id, name).also { cached = it }
        }
    }

    fun setDeviceName(context: Context, rawName: String): DeviceInfo {
        val clean = rawName.trim().take(MAX_NAME_LENGTH).ifBlank { defaultDeviceName() }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cur = current(context)
        prefs.edit().putString(KEY_DEVICE_NAME, clean).apply()
        val updated = cur.copy(name = clean)
        cached = updated
        return updated
    }

    fun autoSyncEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SYNC, true)

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SYNC, enabled)
            .apply()
    }

    fun isWaterSourceMigrated(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WATER_SOURCE_MIGRATED, false)

    fun markWaterSourceMigrated(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WATER_SOURCE_MIGRATED, true)
            .apply()
    }

    private fun defaultDeviceName(): String {
        val model = runCatching { Build.MODEL }.getOrNull()?.trim().orEmpty()
        return model.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
            ?.take(MAX_NAME_LENGTH)
            ?: "我的手机"
    }
}
