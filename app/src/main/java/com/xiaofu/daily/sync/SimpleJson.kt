package com.xiaofu.daily.sync

/**
 * 极简纯 Kotlin JSON 编解码器（零第三方依赖，可在 Android 与 JVM 单测共用）。
 *
 * 支持 Map<String, Any?>、List<Any?>、String、Long/Int/Double、Boolean、null，
 * 带嵌套深度限制与严格语法校验，避免解析畸形局域网报文时栈溢出或静默吞错。
 */
object SimpleJson {

    private const val MAX_DEPTH = 32

    fun encode(value: Any?): String = buildString { writeValue(this, value) }

    @Suppress("UNCHECKED_CAST")
    fun decodeObject(text: String): Map<String, Any?> {
        val parsed = Parser(text).parseRoot()
        return parsed as? Map<String, Any?>
            ?: throw IllegalArgumentException("JSON 根节点必须是对象")
    }

    private fun writeValue(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Byte, is Short, is Int, is Long -> out.append(value.toString())
            is Number -> {
                val d = value.toDouble()
                if (d.isNaN() || d.isInfinite()) out.append("null") else out.append(value.toString())
            }
            is String -> writeString(out, value)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(out, k.toString())
                    out.append(':')
                    writeValue(out, v)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    writeValue(out, item)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("不支持的 JSON 值类型：${value::class.java.name}")
        }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append("\\u")
                    val hex = ch.code.toString(16).padStart(4, '0')
                    out.append(hex)
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWs()
            val v = parseValue(0)
            skipWs()
            if (pos != src.length) throw IllegalArgumentException("JSON 末尾存在多余字符（pos=$pos）")
            return v
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON 嵌套过深")
            skipWs()
            if (pos >= src.length) throw IllegalArgumentException("JSON 意外结束")
            return when (val ch = src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("非法 JSON 字符 '$ch'（pos=$pos）")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("JSON 对象键必须是字符串（pos=$pos）")
                }
                val key = parseString()
                skipWs()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("JSON 缺少冒号（pos=$pos）")
                }
                pos++
                map[key] = parseValue(depth)
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("JSON 对象未闭合")
                when (src[pos++]) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw IllegalArgumentException("JSON 对象缺少逗号或右括号（pos=${pos - 1}）")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list += parseValue(depth)
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("JSON 数组未闭合")
                when (src[pos++]) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw IllegalArgumentException("JSON 数组缺少逗号或右括号（pos=${pos - 1}）")
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val out = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return out.toString()
                if (ch == '\\') {
                    if (pos >= src.length) throw IllegalArgumentException("JSON 字符串转义未结束")
                    when (val esc = src[pos++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("JSON Unicode 转义不完整")
                            val code = src.substring(pos, pos + 4).toIntOrNull(16)
                                ?: throw IllegalArgumentException("JSON Unicode 转义非法")
                            out.append(code.toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("JSON 非法转义 '\\$esc'")
                    }
                } else if (ch.code < 0x20) {
                    throw IllegalArgumentException("JSON 字符串包含未转义控制字符")
                } else {
                    out.append(ch)
                }
            }
            throw IllegalArgumentException("JSON 字符串未闭合")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            var isFloat = false
            val intStart = pos
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos == intStart) throw IllegalArgumentException("JSON 数字格式非法（pos=$start）")
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                val fracStart = pos
                while (pos < src.length && src[pos] in '0'..'9') pos++
                if (pos == fracStart) throw IllegalArgumentException("JSON 小数格式非法（pos=$start）")
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                val expStart = pos
                while (pos < src.length && src[pos] in '0'..'9') pos++
                if (pos == expStart) throw IllegalArgumentException("JSON 指数格式非法（pos=$start）")
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("JSON 浮点非法：$token")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("JSON 整数非法：$token")
            }
        }

        private fun <T> expectLiteral(literal: String, result: T): T {
            if (!src.startsWith(literal, pos)) {
                throw IllegalArgumentException("JSON 非法字面量（pos=$pos）")
            }
            pos += literal.length
            return result
        }

        private fun skipWs() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }
    }
}

fun Map<String, Any?>.jStr(key: String): String =
    this[key] as? String ?: throw IllegalArgumentException("缺少字符串字段 $key")

fun Map<String, Any?>.jStrOrNull(key: String): String? =
    this[key]?.let { it as? String ?: throw IllegalArgumentException("字段 $key 必须是字符串或 null") }

fun Map<String, Any?>.jLong(key: String, default: Long? = null): Long {
    val v = this[key] ?: return default ?: throw IllegalArgumentException("缺少整数字段 $key")
    return (v as? Number)?.toLong() ?: throw IllegalArgumentException("字段 $key 必须是整数")
}

fun Map<String, Any?>.jLongOrNull(key: String): Long? {
    val v = this[key] ?: return null
    return (v as? Number)?.toLong() ?: throw IllegalArgumentException("字段 $key 必须是整数或 null")
}

fun Map<String, Any?>.jInt(key: String, default: Int? = null): Int {
    val v = this[key] ?: return default ?: throw IllegalArgumentException("缺少整数字段 $key")
    return (v as? Number)?.toInt() ?: throw IllegalArgumentException("字段 $key 必须是整数")
}

fun Map<String, Any?>.jIntOrNull(key: String): Int? {
    val v = this[key] ?: return null
    return (v as? Number)?.toInt() ?: throw IllegalArgumentException("字段 $key 必须是整数或 null")
}

fun Map<String, Any?>.jDoubleOrNull(key: String): Double? {
    val v = this[key] ?: return null
    return (v as? Number)?.toDouble() ?: throw IllegalArgumentException("字段 $key 必须是数字或 null")
}

fun Map<String, Any?>.jBool(key: String, default: Boolean = false): Boolean {
    val v = this[key] ?: return default
    return v as? Boolean ?: throw IllegalArgumentException("字段 $key 必须是布尔值")
}

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.jObjOrNull(key: String): Map<String, Any?>? =
    this[key]?.let { it as? Map<String, Any?> ?: throw IllegalArgumentException("字段 $key 必须是对象或 null") }

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.jList(key: String): List<Any?> {
    val v = this[key] ?: return emptyList()
    return v as? List<Any?> ?: throw IllegalArgumentException("字段 $key 必须是数组")
}
