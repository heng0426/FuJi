package com.xiaofu.daily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushStatusTest {

    @Test
    fun noRecordIsNotDue() {
        val status = BrushStatus(lastAt = null, daysSince = null, cycleDays = 2)
        assertFalse(status.isDue)
        assertEquals(0L, status.daysUntilDue)
        assertNull(status.daysSince)
    }

    @Test
    fun brushedTodayIsNotDue() {
        val status = BrushStatus(lastAt = 1L, daysSince = 0, cycleDays = 2)
        assertFalse(status.isDue)
        assertEquals(2L, status.daysUntilDue)
    }

    @Test
    fun oneDayBeforeCycleStillHasOneDayLeft() {
        val status = BrushStatus(lastAt = 1L, daysSince = 1, cycleDays = 2)
        assertFalse(status.isDue)
        assertEquals(1L, status.daysUntilDue)
    }

    @Test
    fun reachingCycleIsDue() {
        val status = BrushStatus(lastAt = 1L, daysSince = 2, cycleDays = 2)
        assertTrue(status.isDue)
        assertEquals(0L, status.daysUntilDue)
    }

    @Test
    fun overdueStaysDueWithoutNegativeCountdown() {
        val status = BrushStatus(lastAt = 1L, daysSince = 9, cycleDays = 3)
        assertTrue(status.isDue)
        assertEquals(0L, status.daysUntilDue)
    }
}
