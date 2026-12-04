package com.xiaofu.daily.data.local.model

/** 记录类型，与时间线图标、Tab 样式一一映射。DB 存常量名，上线后不可改名。 */
enum class RecordType {
    WATER,
    FOOD,
    WEIGHT,
    DEWORM,
    VACCINE,
    ANOMALY,
    VET,

    /** 口腔刷牙：只写 occurredAt / note / 照片，不占用类型专属列 */
    BRUSH,
}

/** 喂食类别：主粮 / 加餐 */
enum class MealKind {
    MAIN,
    SNACK,
}

/** 驱虫类别：内驱 / 外驱 */
enum class DewormKind {
    INTERNAL,
    EXTERNAL,
}

/** 异常严重程度：轻 / 中 / 重 */
enum class Severity {
    LIGHT,
    MEDIUM,
    HEAVY,
}

/** 性别，未填写时为 null */
enum class Gender {
    MALE,
    FEMALE,
}

/** 刷牙配合度 5 档，库内按 1–5 存序号，null 表示未填写 */
val BrushCooperationLabels = listOf("非常抗拒", "轻微抗拒", "一般", "比较配合", "非常配合")

/** 序号 → 文案；越界或为空返回 null */
fun brushCooperationLabel(level: Int?): String? =
    level?.let { BrushCooperationLabels.getOrNull(it - 1) }
