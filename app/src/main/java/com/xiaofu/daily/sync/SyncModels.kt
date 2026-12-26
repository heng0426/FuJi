package com.xiaofu.daily.sync

import com.xiaofu.daily.data.local.model.DewormKind
import com.xiaofu.daily.data.local.model.Gender
import com.xiaofu.daily.data.local.model.MealKind
import com.xiaofu.daily.data.local.model.RecordType
import com.xiaofu.daily.data.local.model.Severity
import kotlin.math.roundToInt

const val SYNC_PROTOCOL_VERSION = 1

data class SyncPhotoRef(
    val fileName: String,
    val sortOrder: Int,
    val sha256: String? = null,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "file_name" to fileName,
        "sort_order" to sortOrder,
        "sha256" to sha256,
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): SyncPhotoRef {
            val name = m.jStr("file_name")
            if (!SyncPhotoFiles.isValidName(name)) {
                throw IllegalArgumentException("非法照片文件名：$name")
            }
            return SyncPhotoRef(
                fileName = name,
                sortOrder = m.jInt("sort_order", 0),
                sha256 = m.jStrOrNull("sha256"),
            )
        }
    }
}

data class SyncRecordPayload(
    val syncId: String,
    val petId: Long = 1L,
    val type: RecordType,
    val occurredAt: Long,
    val note: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val sourceDeviceId: String? = null,
    val sourceDeviceName: String? = null,
    val updatedByDeviceId: String = "",
    val amountMl: Int? = null,
    val mealKind: MealKind? = null,
    val servingCount: Double? = null,
    val gramsPerServing: Int? = null,
    val totalGrams: Int? = null,
    val snackType: String? = null,
    val weightGrams: Int? = null,
    val dewormKind: DewormKind? = null,
    val medicine: String? = null,
    val nextDueDate: Long? = null,
    val vaccineName: String? = null,
    val anomalyCategory: String? = null,
    val severity: Severity? = null,
    val vetHospital: String? = null,
    val vetDoctor: String? = null,
    val vetDiagnosis: String? = null,
    val vetCostYuan: Int? = null,
    val brushCooperation: Int? = null,
    val brushToothpaste: String? = null,
    val brushMouthStatus: String? = null,
    val momentTags: String? = null,
    val photos: List<SyncPhotoRef> = emptyList(),
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "sync_id" to syncId,
        "pet_id" to petId,
        "type" to type.name,
        "occurred_at" to occurredAt,
        "note" to note,
        "created_at" to createdAt,
        "updated_at" to updatedAt,
        "deleted_at" to deletedAt,
        "source_device_id" to sourceDeviceId,
        "source_device_name" to sourceDeviceName,
        "updated_by_device_id" to updatedByDeviceId,
        "amount_ml" to amountMl,
        "meal_kind" to mealKind?.name,
        "serving_count" to servingCount?.roundToInt(),
        "grams_per_serving" to gramsPerServing,
        "total_grams" to totalGrams,
        "snack_type" to snackType,
        "weight_grams" to weightGrams,
        "deworm_kind" to dewormKind?.name,
        "medicine" to medicine,
        "next_due_date" to nextDueDate,
        "vaccine_name" to vaccineName,
        "anomaly_category" to anomalyCategory,
        "severity" to severity?.name,
        "vet_hospital" to vetHospital,
        "vet_doctor" to vetDoctor,
        "vet_diagnosis" to vetDiagnosis,
        "vet_cost_yuan" to vetCostYuan,
        "brush_cooperation" to brushCooperation,
        "brush_toothpaste" to brushToothpaste,
        "brush_mouth_status" to brushMouthStatus,
        "moment_tags" to momentTags,
        "photos" to photos.map { it.toMap() },
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): SyncRecordPayload {
            val syncId = m.jStr("sync_id").trim()
            if (syncId.isEmpty()) throw IllegalArgumentException("记录缺少 sync_id")
            val typeName = m.jStr("type")
            val type = RecordType.entries.firstOrNull { it.name == typeName }
                ?: throw IllegalArgumentException("未知记录类型：$typeName")
            return SyncRecordPayload(
                syncId = syncId,
                petId = m.jLong("pet_id", 1L),
                type = type,
                occurredAt = m.jLong("occurred_at"),
                note = m.jStrOrNull("note"),
                createdAt = m.jLong("created_at"),
                updatedAt = m.jLong("updated_at"),
                deletedAt = m.jLongOrNull("deleted_at"),
                sourceDeviceId = m.jStrOrNull("source_device_id"),
                sourceDeviceName = m.jStrOrNull("source_device_name"),
                updatedByDeviceId = m.jStrOrNull("updated_by_device_id").orEmpty(),
                amountMl = m.jIntOrNull("amount_ml"),
                mealKind = m.jStrOrNull("meal_kind")?.let { raw ->
                    MealKind.entries.firstOrNull { it.name == raw }
                        ?: throw IllegalArgumentException("未知 meal_kind：$raw")
                },
                servingCount = m.jDoubleOrNull("serving_count")?.roundToInt()?.coerceIn(1, 20)?.toDouble(),
                gramsPerServing = m.jIntOrNull("grams_per_serving"),
                totalGrams = m.jIntOrNull("total_grams"),
                snackType = m.jStrOrNull("snack_type"),
                weightGrams = m.jIntOrNull("weight_grams"),
                dewormKind = m.jStrOrNull("deworm_kind")?.let { raw ->
                    DewormKind.entries.firstOrNull { it.name == raw }
                        ?: throw IllegalArgumentException("未知 deworm_kind：$raw")
                },
                medicine = m.jStrOrNull("medicine"),
                nextDueDate = m.jLongOrNull("next_due_date"),
                vaccineName = m.jStrOrNull("vaccine_name"),
                anomalyCategory = m.jStrOrNull("anomaly_category"),
                severity = m.jStrOrNull("severity")?.let { raw ->
                    Severity.entries.firstOrNull { it.name == raw }
                        ?: throw IllegalArgumentException("未知 severity：$raw")
                },
                vetHospital = m.jStrOrNull("vet_hospital"),
                vetDoctor = m.jStrOrNull("vet_doctor"),
                vetDiagnosis = m.jStrOrNull("vet_diagnosis"),
                vetCostYuan = m.jIntOrNull("vet_cost_yuan"),
                brushCooperation = m.jIntOrNull("brush_cooperation"),
                brushToothpaste = m.jStrOrNull("brush_toothpaste"),
                brushMouthStatus = m.jStrOrNull("brush_mouth_status"),
                momentTags = m.jStrOrNull("moment_tags"),
                photos = m.jList("photos").map { SyncPhotoRef.fromMap(it as Map<String, Any?>) },
            )
        }
    }
}

data class SyncProfilePayload(
    val name: String,
    val birthdayDay: Long? = null,
    val breed: String? = null,
    val gender: Gender? = null,
    val photoFile: String? = null,
    val photoSha256: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val updatedByDeviceId: String = "",
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "birthday_day" to birthdayDay,
        "breed" to breed,
        "gender" to gender?.name,
        "photo_file" to photoFile,
        "photo_sha256" to photoSha256,
        "created_at" to createdAt,
        "updated_at" to updatedAt,
        "updated_by_device_id" to updatedByDeviceId,
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): SyncProfilePayload {
            val photo = m.jStrOrNull("photo_file")?.also {
                if (!SyncPhotoFiles.isValidName(it)) throw IllegalArgumentException("非法头像文件名：$it")
            }
            return SyncProfilePayload(
                name = m.jStr("name").trim().ifBlank { "小福" },
                birthdayDay = m.jLongOrNull("birthday_day"),
                breed = m.jStrOrNull("breed"),
                gender = m.jStrOrNull("gender")?.let { raw ->
                    Gender.entries.firstOrNull { it.name == raw }
                        ?: throw IllegalArgumentException("未知 gender：$raw")
                },
                photoFile = photo,
                photoSha256 = m.jStrOrNull("photo_sha256"),
                createdAt = m.jLong("created_at", 0L),
                updatedAt = m.jLong("updated_at", 0L),
                updatedByDeviceId = m.jStrOrNull("updated_by_device_id").orEmpty(),
            )
        }
    }
}

data class SyncTagPayload(
    val name: String,
    val isPreset: Boolean,
    val sortOrder: Int,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val updatedByDeviceId: String = "",
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "is_preset" to isPreset,
        "sort_order" to sortOrder,
        "updated_at" to updatedAt,
        "deleted_at" to deletedAt,
        "updated_by_device_id" to updatedByDeviceId,
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): SyncTagPayload = SyncTagPayload(
            name = m.jStr("name"),
            isPreset = m.jBool("is_preset", false),
            sortOrder = m.jInt("sort_order", 0),
            updatedAt = m.jLong("updated_at", 0L),
            deletedAt = m.jLongOrNull("deleted_at"),
            updatedByDeviceId = m.jStrOrNull("updated_by_device_id").orEmpty(),
        )
    }
}

data class SyncSettingPayload(
    val key: String,
    val value: String,
    val updatedAt: Long,
    val updatedByDeviceId: String = "",
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "key" to key,
        "value" to value,
        "updated_at" to updatedAt,
        "updated_by_device_id" to updatedByDeviceId,
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): SyncSettingPayload = SyncSettingPayload(
            key = m.jStr("key"),
            value = m.jStr("value"),
            updatedAt = m.jLong("updated_at", 0L),
            updatedByDeviceId = m.jStrOrNull("updated_by_device_id").orEmpty(),
        )
    }
}

data class SyncDeltaPayload(
    val records: List<SyncRecordPayload> = emptyList(),
    val profile: SyncProfilePayload? = null,
    val tags: List<SyncTagPayload> = emptyList(),
    val settings: List<SyncSettingPayload> = emptyList(),
    val currentSeq: Long = 0L,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "records" to records.map { it.toMap() },
        "profile" to profile?.toMap(),
        "tags" to tags.map { it.toMap() },
        "settings" to settings.map { it.toMap() },
        "current_seq" to currentSeq,
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): SyncDeltaPayload = SyncDeltaPayload(
            records = m.jList("records").map { SyncRecordPayload.fromMap(it as Map<String, Any?>) },
            profile = m.jObjOrNull("profile")?.let { SyncProfilePayload.fromMap(it) },
            tags = m.jList("tags").map { SyncTagPayload.fromMap(it as Map<String, Any?>) },
            settings = m.jList("settings").map { SyncSettingPayload.fromMap(it as Map<String, Any?>) },
            currentSeq = m.jLong("current_seq", 0L),
        )
    }
}

data class SyncApplyStats(
    val insertedRecords: Int = 0,
    val updatedRecords: Int = 0,
    val deletedRecords: Int = 0,
    val profileUpdated: Boolean = false,
    val tagsUpdated: Int = 0,
    val settingsUpdated: Int = 0,
) {
    val totalChanges: Int
        get() = insertedRecords + updatedRecords + deletedRecords +
            (if (profileUpdated) 1 else 0) + tagsUpdated + settingsUpdated

    operator fun plus(other: SyncApplyStats): SyncApplyStats = SyncApplyStats(
        insertedRecords = insertedRecords + other.insertedRecords,
        updatedRecords = updatedRecords + other.updatedRecords,
        deletedRecords = deletedRecords + other.deletedRecords,
        profileUpdated = profileUpdated || other.profileUpdated,
        tagsUpdated = tagsUpdated + other.tagsUpdated,
        settingsUpdated = settingsUpdated + other.settingsUpdated,
    )

    fun summaryText(): String {
        val parts = buildList {
            if (insertedRecords > 0) add("新增 $insertedRecords 条")
            if (updatedRecords > 0) add("更新 $updatedRecords 条")
            if (deletedRecords > 0) add("删除 $deletedRecords 条")
            if (isEmpty() && (profileUpdated || tagsUpdated > 0 || settingsUpdated > 0)) {
                add("设置已更新")
            }
        }
        return parts.joinToString("、")
    }
}

/** 确定性 LWW 比较：时间新者胜出；时间相同按设备 ID 字典序裁决；双方都是 0（默认种子）不覆盖 */
fun remoteWinsLww(
    remoteUpdatedAt: Long,
    remoteUpdatedBy: String,
    localUpdatedAt: Long,
    localUpdatedBy: String,
): Boolean {
    if (remoteUpdatedAt <= 0L && localUpdatedAt <= 0L) return false
    return if (remoteUpdatedAt != localUpdatedAt) {
        remoteUpdatedAt > localUpdatedAt
    } else {
        remoteUpdatedBy > localUpdatedBy
    }
}
