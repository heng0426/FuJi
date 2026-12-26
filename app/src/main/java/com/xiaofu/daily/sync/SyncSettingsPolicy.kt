package com.xiaofu.daily.sync

import com.xiaofu.daily.data.SettingsKeys

/**
 * 参与多手机局域网同步的 settings 键白名单。
 *
 * 提醒开关/时间、记录页排序、首页快捷排序、纯输入记忆（上次喝水/份数/体重/加餐类型）留在各机本地，
 * 不递增 local_seq，也不随同步覆盖对方。
 */
object SyncSettingsPolicy {

    private val EXACT_KEYS = setOf(
        SettingsKeys.DEWORM_INTERNAL_DAYS,
        SettingsKeys.DEWORM_EXTERNAL_DAYS,
        SettingsKeys.BRUSH_CYCLE_DAYS,
        SettingsKeys.FOOD_PRESETS,
        SettingsKeys.DEWORM_MEDICINE_TAGS,
        SettingsKeys.VACCINE_NAME_TAGS,
        SettingsKeys.SNACK_TYPE_TAGS,
        SettingsKeys.MOMENT_TAGS,
        SettingsKeys.WATER_BOTTLE_LAST_LEFT,
        SettingsKeys.WATER_BOWL_LAST_LEFT,
        SettingsKeys.SERVING_GRAMS,
        SettingsKeys.SNACK_GRAMS,
    )

    private val PREFIXES = listOf(
        SettingsKeys.SNACK_SERVINGS_BY_TYPE_PREFIX,
        SettingsKeys.SNACK_GRAMS_BY_TYPE_PREFIX,
    )

    fun isSynced(key: String): Boolean =
        key in EXACT_KEYS || PREFIXES.any { key.startsWith(it) }
}
