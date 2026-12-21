package com.xiaofu.daily.data

import com.xiaofu.daily.data.local.entity.SettingEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class SnackMemoryTest {

    @Test
    fun parsesEachSnackTypeIndependently() {
        val rows = listOf(
            SettingEntity(SettingsKeys.snackServingsKey("冻干"), "1"),
            SettingEntity(SettingsKeys.snackGramsKey("冻干"), "5"),
            SettingEntity(SettingsKeys.snackServingsKey("罐头"), "2"),
            SettingEntity(SettingsKeys.snackGramsKey("罐头"), "30"),
        )
        assertEquals(
            mapOf("冻干" to SnackDefaults(1, 5), "罐头" to SnackDefaults(2, 30)),
            parseSnackMemories(rows),
        )
    }

    @Test
    fun skipsIncompleteOrInvalidEntriesAndIgnoresOtherKeys() {
        val rows = listOf(
            SettingEntity(SettingsKeys.snackServingsKey("缺克重"), "2"),
            SettingEntity(SettingsKeys.snackGramsKey("缺份数"), "10"),
            SettingEntity(SettingsKeys.snackServingsKey("份数非法"), "abc"),
            SettingEntity(SettingsKeys.snackGramsKey("份数非法"), "5"),
            SettingEntity(SettingsKeys.snackServingsKey("克重非法"), "3"),
            SettingEntity(SettingsKeys.snackGramsKey("克重非法"), "abc"),
            SettingEntity(SettingsKeys.SNACK_GRAMS, "15"),
            SettingEntity(SettingsKeys.SNACK_SERVINGS, "1"),
        )
        assertEquals(emptyMap<String, SnackDefaults>(), parseSnackMemories(rows))
    }

    @Test
    fun clampsValuesAndKeepsColonsInTypeName() {
        val rows = listOf(
            SettingEntity(SettingsKeys.snackServingsKey("a:b"), "0"),
            SettingEntity(SettingsKeys.snackGramsKey("a:b"), "999"),
        )
        assertEquals(mapOf("a:b" to SnackDefaults(1, 200)), parseSnackMemories(rows))
    }
}
