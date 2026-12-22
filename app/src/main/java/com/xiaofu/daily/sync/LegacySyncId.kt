package com.xiaofu.daily.sync

import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * 存量历史记录（DB v3 及以前 / ZIP 备份 v1–v2）确定性 sync_id 生成器。
 *
 * 通过固有内容字段计算指纹，并在同一批按 id 升序遍历时附带局部出现序号（通常为 0），
 * 保证两台曾导入同一份旧版备份的手机升级后得到完全相同的 UUID，首次同步自动去重不翻倍。
 */
object LegacySyncId {

    private const val NAMESPACE_PREFIX = "XIAOFU-LEGACY-V1:"

    data class Fields(
        val type: String,
        val occurredAt: Long,
        val createdAt: Long,
        val amountMl: Int?,
        val mealKind: String?,
        val servingCount: Double?,
        val gramsPerServing: Int?,
        val totalGrams: Int?,
        val snackType: String?,
        val weightGrams: Int?,
        val dewormKind: String?,
        val medicine: String?,
        val nextDueDate: Long?,
        val vaccineName: String?,
        val anomalyCategory: String?,
        val severity: String?,
        val vetHospital: String?,
        val vetDoctor: String?,
        val vetDiagnosis: String?,
        val vetCostYuan: Int?,
        val brushCooperation: Int?,
        val brushToothpaste: String?,
        val brushMouthStatus: String?,
        val note: String?,
    )

    /** 长度前缀拼接，彻底避免字段值内含分隔符导致碰撞 */
    fun canonical(fields: Fields): String {
        val normServings = fields.servingCount?.roundToInt()?.coerceIn(1, 20)
        val parts = listOf(
            fields.type,
            fields.occurredAt.toString(),
            fields.createdAt.toString(),
            fields.amountMl?.toString(),
            fields.mealKind,
            normServings?.toString(),
            fields.gramsPerServing?.toString(),
            fields.totalGrams?.toString(),
            fields.snackType,
            fields.weightGrams?.toString(),
            fields.dewormKind,
            fields.medicine,
            fields.nextDueDate?.toString(),
            fields.vaccineName,
            fields.anomalyCategory,
            fields.severity,
            fields.vetHospital,
            fields.vetDoctor,
            fields.vetDiagnosis,
            fields.vetCostYuan?.toString(),
            fields.brushCooperation?.toString(),
            fields.brushToothpaste,
            fields.brushMouthStatus,
            fields.note,
        )
        return buildString {
            parts.forEachIndexed { idx, value ->
                if (idx > 0) append('|')
                if (value == null) {
                    append('-')
                } else {
                    append(value.length)
                    append(':')
                    append(value)
                }
            }
        }
    }

    /** 根据规范指纹 + 同内容局部序号派生 RFC 4122 v5 风格 UUID 字符串 */
    fun uuidFor(canonical: String, occurrenceIndex: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$NAMESPACE_PREFIX$canonical#$occurrenceIndex".toByteArray(Charsets.UTF_8))
        val bytes = digest.copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x50).toByte() // version 5
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte() // RFC 4122 variant
        return buildString(36) {
            for (i in 0 until 16) {
                if (i == 4 || i == 6 || i == 8 || i == 10) append('-')
                val b = bytes[i].toInt() and 0xFF
                append(HEX[b ushr 4])
                append(HEX[b and 0x0F])
            }
        }
    }

    /** 按输入顺序（调用方应保证 id ASC）批量生成确定性 sync_id */
    fun assignBatch(items: List<Fields>): List<String> {
        val counts = HashMap<String, Int>(items.size)
        return items.map { fields ->
            val key = canonical(fields)
            val occ = counts.getOrDefault(key, 0)
            counts[key] = occ + 1
            uuidFor(key, occ)
        }
    }

    private const val HEX = "0123456789abcdef"
}
