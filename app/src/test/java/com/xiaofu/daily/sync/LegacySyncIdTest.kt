package com.xiaofu.daily.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacySyncIdTest {

    private fun sampleFields(
        note: String? = null,
        servingCount: Double? = null,
        amountMl: Int? = 80,
        type: String = "WATER",
        occurredAt: Long = 1_700_000_000_000L,
        createdAt: Long = 1_700_000_000_000L,
    ) = LegacySyncId.Fields(
        type = type,
        occurredAt = occurredAt,
        createdAt = createdAt,
        amountMl = amountMl,
        mealKind = if (type == "FOOD") "MAIN" else null,
        servingCount = servingCount,
        gramsPerServing = if (type == "FOOD") 15 else null,
        totalGrams = if (type == "FOOD") 15 else null,
        snackType = null,
        weightGrams = null,
        dewormKind = null,
        medicine = null,
        nextDueDate = null,
        vaccineName = null,
        anomalyCategory = null,
        severity = null,
        vetHospital = null,
        vetDoctor = null,
        vetDiagnosis = null,
        vetCostYuan = null,
        brushCooperation = null,
        brushToothpaste = null,
        brushMouthStatus = null,
        note = note,
    )

    @Test
    fun sameLegacyRecordsProduceIdenticalV5Uuids() {
        val batchA = listOf(sampleFields(amountMl = 60), sampleFields(amountMl = 120, note = "饭后"))
        val batchB = listOf(sampleFields(amountMl = 60), sampleFields(amountMl = 120, note = "饭后"))
        val idsA = LegacySyncId.assignBatch(batchA)
        val idsB = LegacySyncId.assignBatch(batchB)

        assertEquals(idsA, idsB)
        idsA.forEach { uuid ->
            assertEquals(36, uuid.length)
            assertEquals('5', uuid[14])
        }
    }

    @Test
    fun duplicateRecordsInSameBatchGetDistinctDeterministicIds() {
        val dup = sampleFields(amountMl = 100)
        val ids = LegacySyncId.assignBatch(listOf(dup, dup))
        assertNotEquals(ids[0], ids[1])

        val idsAgain = LegacySyncId.assignBatch(listOf(dup, dup))
        assertEquals(ids, idsAgain)
    }

    @Test
    fun halfServingMatchesNormalizedWholeServing() {
        val half = LegacySyncId.canonical(sampleFields(type = "FOOD", amountMl = null, servingCount = 0.5))
        val one = LegacySyncId.canonical(sampleFields(type = "FOOD", amountMl = null, servingCount = 1.0))
        assertEquals(half, one)
        assertEquals(LegacySyncId.uuidFor(half, 0), LegacySyncId.uuidFor(one, 0))
    }

    @Test
    fun lengthPrefixPreventsDelimiterCollisions() {
        val a = LegacySyncId.canonical(sampleFields(note = "a|b:c"))
        val b = LegacySyncId.canonical(sampleFields(note = "a|b"))
        assertNotEquals(a, b)
        assertTrue(a != b)
    }
}
