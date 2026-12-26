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

    /** 碎碎念：记录宠物日常想法、照片与可选心情/场景标签 */
    MOMENT,
}

/** 首页快捷与「更多」页 9 项动作；默认顺序与 1.11.0 习惯一致，前 3 项固定显示在首页。 */
enum class QuickAction {
    WATER,
    BRUSH,
    SNACK,
    MAIN_FOOD,
    WEIGHT,
    DEWORM,
    VACCINE,
    VET,
    ANOMALY,
}

/** 解析本机保存的「更多」排序；缺项自动按默认顺序补齐，无效项忽略 */
fun parseQuickActionOrder(raw: String?): List<QuickAction> {
    val saved = raw
        ?.split(",")
        ?.mapNotNull { name -> QuickAction.entries.firstOrNull { it.name == name.trim() } }
        ?.distinct()
        .orEmpty()
    return saved + QuickAction.entries.filterNot { it in saved }
}

/** 序列化「更多」排序 */
fun serializeQuickActionOrder(order: List<QuickAction>): String =
    (order.distinct() + QuickAction.entries.filterNot { it in order }).joinToString(",") { it.name }

/** 碎碎念标签快照编码（纯 Kotlin JSON 数组，避免单测依赖 Android org.json） */
fun encodeMomentTags(tags: List<String>): String? {
    val clean = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (clean.isEmpty()) return null
    return buildString {
        append('[')
        clean.forEachIndexed { idx, tag ->
            if (idx > 0) append(',')
            append('"')
            for (ch in tag) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }
        append(']')
    }
}

/** 碎碎念标签快照解码；非法或空值返回空列表 */
fun decodeMomentTags(raw: String?): List<String> {
    val text = raw?.trim().orEmpty()
    if (text.length < 2 || text.first() != '[' || text.last() != ']') return emptyList()
    val result = ArrayList<String>()
    var i = 1
    val end = text.length - 1
    while (i < end) {
        while (i < end && (text[i] == ' ' || text[i] == ',' || text[i] == '\n' || text[i] == '\r' || text[i] == '\t')) {
            i++
        }
        if (i >= end) break
        if (text[i] != '"') return emptyList()
        i++
        val sb = StringBuilder()
        var closed = false
        while (i < end) {
            val ch = text[i++]
            if (ch == '\\' && i < end) {
                when (val esc = text[i++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> if (i + 4 <= end) {
                        val hex = text.substring(i, i + 4).toIntOrNull(16) ?: return emptyList()
                        sb.append(hex.toChar())
                        i += 4
                    } else {
                        return emptyList()
                    }
                    else -> sb.append(esc)
                }
            } else if (ch == '"') {
                closed = true
                break
            } else {
                sb.append(ch)
            }
        }
        if (!closed) return emptyList()
        val item = sb.toString().trim()
        if (item.isNotEmpty() && item !in result) result.add(item)
    }
    return result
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
