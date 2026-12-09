package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.DailyMetricsDao
import com.localspanish.accelerator.data.db.DailyMetricsEntity
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class DailyMetricsRepository(private val dao: DailyMetricsDao) {

    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun todayIso(zoneId: ZoneId = ZoneId.systemDefault()): String =
        LocalDate.now(zoneId).format(dateFormatter)

    suspend fun ensureToday(dateIso: String = todayIso()): DailyMetricsEntity {
        val existing = dao.get(dateIso)
        if (existing != null) return existing
        val created = DailyMetricsEntity(dateIso = dateIso)
        dao.insertIfMissing(created)
        return dao.get(dateIso) ?: created
    }

    suspend fun recordSessionCompleted(dateIso: String = todayIso(), wordsMastered: Int = 0) {
        dao.insertIfMissing(DailyMetricsEntity(dateIso = dateIso))
        dao.incrementSessionsCompleted(dateIso)
        if (wordsMastered > 0) dao.incrementWordsMastered(dateIso, wordsMastered)
    }

    suspend fun addListeningSeconds(seconds: Int, dateIso: String = todayIso()) {
        if (seconds <= 0) return
        dao.insertIfMissing(DailyMetricsEntity(dateIso = dateIso))
        dao.addListeningSeconds(dateIso, seconds)
    }

    suspend fun addSpeakingSeconds(seconds: Int, dateIso: String = todayIso()) {
        if (seconds <= 0) return
        dao.insertIfMissing(DailyMetricsEntity(dateIso = dateIso))
        dao.addSpeakingSeconds(dateIso, seconds)
    }

    suspend fun recent(count: Int = 30): List<DailyMetricsEntity> = dao.getRecent(count)
}
