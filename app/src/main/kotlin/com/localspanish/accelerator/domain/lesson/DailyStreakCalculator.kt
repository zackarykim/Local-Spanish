package com.localspanish.accelerator.domain.lesson


import com.localspanish.accelerator.data.db.DailyMetricsEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object DailyStreakCalculator {

    fun currentStreak(metrics: List<DailyMetricsEntity>, todayIso: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)): Int {
        val activeDates = metrics
            .filter { it.sessionsCompleted > 0 || it.listeningSeconds > 0 || it.speakingSeconds > 0 || it.wordsMastered > 0 }
            .mapNotNull { runCatching { LocalDate.parse(it.dateIso, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull() }
            .toSet()
        if (activeDates.isEmpty()) return 0

        val today = runCatching { LocalDate.parse(todayIso, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrElse { LocalDate.now() }
        var cursor = when {
            today in activeDates -> today
            today.minusDays(1) in activeDates -> today.minusDays(1)
            else -> return 0
        }

        var streak = 0
        while (cursor in activeDates) {
            streak += 1
            cursor = cursor.minusDays(1)
        }
        return streak
    }
}
