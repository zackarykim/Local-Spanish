package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.DailyMetricsDao
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DailyMetricsRepositoryTest {
    @Test
    fun `recordSessionCompleted inserts today increments session and mastered counts`() = runTest {
        val dao = mockk<DailyMetricsDao>(relaxed = true)
        val repository = DailyMetricsRepository(dao)

        repository.recordSessionCompleted(dateIso = "2026-12-09", wordsMastered = 3)

        coVerify { dao.insertIfMissing(any()) }
        coVerify { dao.incrementSessionsCompleted("2026-12-09") }
        coVerify { dao.incrementWordsMastered("2026-12-09", 3) }
    }
}
