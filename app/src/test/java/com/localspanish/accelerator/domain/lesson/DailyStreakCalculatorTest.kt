package com.localspanish.accelerator.domain.lesson

import com.localspanish.accelerator.data.db.DailyMetricsEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyStreakCalculatorTest {
    @Test
    fun `daily streak counts consecutive active days including today or yesterday`() {
        val metrics = listOf(
            DailyMetricsEntity(dateIso = "2026-12-05", sessionsCompleted = 1),
            DailyMetricsEntity(dateIso = "2026-12-06", listeningSeconds = 30),
            DailyMetricsEntity(dateIso = "2026-12-07", speakingSeconds = 30),
            DailyMetricsEntity(dateIso = "2026-12-08", sessionsCompleted = 1)
        )
        assertEquals(4, DailyStreakCalculator.currentStreak(metrics, "2026-12-08"))
        assertEquals(3, DailyStreakCalculator.currentStreak(metrics.dropLast(1), "2026-12-08"))
        assertEquals(0, DailyStreakCalculator.currentStreak(metrics.dropLast(2), "2026-12-08"))
    }
}
