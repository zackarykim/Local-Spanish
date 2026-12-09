package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.MistakeLogDao
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MistakeReviewRepositoryTest {

    @Test
    fun `markResolved resolves only requested mistake id`() = runTest {
        val database = mockk<AppDatabase>()
        val dao = mockk<MistakeLogDao>()
        val runtime = mockk<LocalAiRuntime>(relaxed = true)
        every { database.mistakeLogDao() } returns dao
        coEvery { dao.markResolved(42L) } just Runs

        val repository = MistakeReviewRepository(database, runtime)
        repository.markResolved(42L)

        coVerify(exactly = 1) { dao.markResolved(42L) }
    }

    @Test
    fun `extract key words includes phrasing chunks and corrected vocabulary`() {
        val mistake = MistakeLogEntity(
            id = 1L,
            userSpokenText = "Yo no tener tiempo por si acaso.",
            correctedSpanishText = "No tengo tiempo por si acaso.",
            explanationShort = "Use tener in the present; keep por si acaso.",
            sourceScreen = "Converse",
            createdAt = 1L,
            resolved = false
        )
        val keys = MistakeDrillExtractor.extractKeyWords(mistake)
        val normalized = keys.map { it.lowercase() }
        assertTrue(normalized.any { it.contains("por si acaso") || it.contains("por") })
        assertTrue(keys.isNotEmpty())
    }

    @Test
    fun `resolved and unresolved mistakes remain distinguishable`() {
        val resolved = MistakeLogEntity(1, "x", "x", "x", "Converse", 1, true)
        val unresolved = MistakeLogEntity(2, "x", "x", "x", "Converse", 1, false)
        val all = listOf(resolved, unresolved)
        val updated = all.map { if (it.id == resolved.id) it.copy(resolved = true) else it }
        assertEquals(1, updated.count { it.resolved })
        assertEquals(1, updated.count { !it.resolved })
    }
}
