package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.SentenceCardDao
import com.localspanish.accelerator.data.db.SentenceCardEntity
import com.localspanish.accelerator.data.db.WordDao
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonRepositoryTest {
    @Test
    fun `twelve matching seeded sentences load immediately without rendered audio`() = runTest {
        val db = mockk<AppDatabase>()
        val sentenceDao = mockk<SentenceCardDao>()
        val wordDao = mockk<WordDao>()
        coEvery { db.sentenceCardDao() } returns sentenceDao
        coEvery { db.wordDao() } returns wordDao

        val cards = (1..12).map { index ->
            SentenceCardEntity(
                id = index.toLong(),
                targetWordId = index.toLong(),
                spanishText = "Frase número $index.",
                englishText = "Sentence number $index.",
                audioWavPath = "",
                isUsed = false
            )
        }
        val words = (1..12).map { index ->
            WordEntity(id = index.toLong(), rank = index, spanish = "palabra$index", english = "word$index", pos = "noun")
        }
        val ids = (1L..12L).toList()

        coEvery { sentenceDao.getUnused(any()) } returns cards
        coEvery { sentenceDao.getRecent(any()) } returns emptyList()
        coEvery { wordDao.getDueOrNew(any(), any()) } returns words.take(12)
        coEvery { wordDao.getByIds(any()) } returns words
        coEvery { wordDao.getKnownWords(any()) } returns emptyList()
        coEvery { wordDao.getRankRange(any(), any()) } returns emptyList()

        val session = LessonRepository(db).loadNextSession()

        requireNotNull(session)
        assertEquals(LessonPlanner.ITEMS_PER_SESSION, session.items.size)
        assertTrue(session.items.all { it.audioWavPath.isBlank() })
        assertTrue(session.items.all { it.card.audioWavPath.isBlank() })
        assertEquals(ids.size, session.items.map { it.targetWord.id }.distinct().size)
    }

    @Test
    fun `lesson plan exposes title focus target vocabulary completion mastery and progress`() = runTest {
        val db = mockk<AppDatabase>()
        val sentenceDao = mockk<SentenceCardDao>()
        val wordDao = mockk<WordDao>()
        coEvery { db.sentenceCardDao() } returns sentenceDao
        coEvery { db.wordDao() } returns wordDao

        val words = (1..24).map { index ->
            WordEntity(
                id = index.toLong(),
                rank = index,
                spanish = "palabra$index",
                english = "word$index",
                pos = "noun",
                fsrsState = when (index % 3) { 0 -> FsrsState.MASTERED; 1 -> FsrsState.NEW; else -> FsrsState.REVIEW }
            )
        }
        val cards = words.map { word ->
            SentenceCardEntity(targetWordId = word.id, spanishText = "Frase ${word.id}.", englishText = "Sentence ${word.id}.", audioWavPath = "")
        }
        coEvery { sentenceDao.getUnused(any()) } returns cards
        coEvery { sentenceDao.getRecent(any()) } returns emptyList()
        coEvery { wordDao.getAll() } returns words
        coEvery { wordDao.getDueOrNew(any(), any()) } returns words.take(24)

        val plan = LessonRepository(db).loadLessonPlan(unitCount = 2)

        assertEquals(2, plan.size)
        assertTrue(plan.all { it.title.isNotBlank() && it.focus.isNotBlank() })
        assertTrue(plan.all { it.targetVocabularyCount == LessonPlanner.ITEMS_PER_SESSION })
        val first = plan.first()
        assertEquals(8, first.completedCount) // indices 1..12: 4 MASTERED + 4 REVIEW; 4 NEW remain
        assertEquals(4, first.masteredCount)
        assertEquals(66, first.progressPercent)
        assertFalse(first.completed)
        assertTrue(first.focusWords.isNotEmpty())
    }

    @Test
    fun `matching due and new cards are promoted ahead of other valid cards`() = runTest {
        val db = mockk<AppDatabase>()
        val sentenceDao = mockk<SentenceCardDao>()
        val wordDao = mockk<WordDao>()
        coEvery { db.sentenceCardDao() } returns sentenceDao
        coEvery { db.wordDao() } returns wordDao

        val extraCards = (1..12).map { index ->
            SentenceCardEntity(id = 100L + index.toLong(), targetWordId = index.toLong() + 1, spanishText = "Extra $index", englishText = "Extra $index", audioWavPath = "")
        }
        val matchingCard = SentenceCardEntity(id = 99, targetWordId = 1, spanishText = "Tengo que salir.", englishText = "I have to leave.", audioWavPath = "")
        val words = (1..12).map { index -> WordEntity(id = index.toLong(), rank = index, spanish = "w$index", english = "w$index", pos = "noun") }

        coEvery { sentenceDao.getUnused(any()) } returns extraCards + matchingCard
        coEvery { sentenceDao.getRecent(any()) } returns emptyList()
        coEvery { wordDao.getDueOrNew(any(), any()) } returns listOf(words.first())
        coEvery { wordDao.getByIds(any()) } returns words + words.first()
        coEvery { wordDao.getKnownWords(any()) } returns emptyList()
        coEvery { wordDao.getRankRange(any(), any()) } returns emptyList()

        val session = requireNotNull(LessonRepository(db).loadNextSession())
        assertEquals(matchingCard.id, session.items.first().card.id)
    }
}
