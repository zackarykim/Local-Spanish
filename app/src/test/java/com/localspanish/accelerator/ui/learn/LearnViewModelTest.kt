package com.localspanish.accelerator.ui.learn

import com.localspanish.accelerator.data.db.FsrsRating
import com.localspanish.accelerator.data.db.MistakeLogDao
import com.localspanish.accelerator.data.db.SentenceCardDao
import com.localspanish.accelerator.data.db.SentenceCardEntity
import com.localspanish.accelerator.data.db.WordDao
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.data.repository.DailyMetricsRepository
import com.localspanish.accelerator.data.repository.LessonItem
import com.localspanish.accelerator.data.repository.LessonRepository
import com.localspanish.accelerator.data.repository.LessonSession
import com.localspanish.accelerator.data.repository.MistakeLogRepository
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.MicroResponseQuestionDto
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import com.localspanish.accelerator.domain.srs.FsrsScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnViewModelTest {
    @Test
    fun `completing twelve items persists FSRS sentence use metrics and session streak increments once`() = runTest {
        val lessonRepository = mockk<LessonRepository>()
        val runtime = object : LocalAiRuntime(mockk(relaxed = true)) {
            override suspend fun generateMicroResponseQuestion(
                focusWords: List<WordEntity>,
                knownWords: List<WordEntity>
            ): AiResult<MicroResponseQuestionDto> = AiResult.Success(MicroResponseQuestionDto("¿Qué prefieres hoy?"))
        }
        val wordDao = mockk<WordDao>(relaxed = true)
        val sentenceCardDao = mockk<SentenceCardDao>(relaxed = true)
        val mistakeLogRepository = mockk<MistakeLogRepository>(relaxed = true)
        val dailyMetricsRepository = mockk<DailyMetricsRepository>(relaxed = true)
        val mistakeLogDao = mockk<MistakeLogDao>(relaxed = true)
        val session = testSession(LessonPlanner.ITEMS_PER_SESSION)
        val updatedWords = mutableListOf<WordEntity>()

        coEvery { lessonRepository.loadNextSession() } returns session
        coEvery { wordDao.update(any()) } answers { updatedWords += firstArg<WordEntity>(); Unit }

        val viewModel = LearnViewModel(
            lessonRepository = lessonRepository,
            runtime = runtime,
            scheduler = FsrsScheduler(),
            wordDao = wordDao,
            sentenceCardDao = sentenceCardDao,
            mistakeLogRepository = mistakeLogRepository,
            dailyMetricsRepository = dailyMetricsRepository,
            mistakeLogDao = mistakeLogDao
        )

        viewModel.startSession()
        repeat(4) { viewModel.rateCurrent(FsrsRating.GOOD) }
        repeat(3) { viewModel.advanceFromShadowingForUi() }
        repeat(3) { viewModel.advanceFromClozeForUi() }
        repeat(2) { viewModel.advanceFromMicroResponseForUi() }

        val completedState = viewModel.state.value
        assertTrue(completedState.sessionCompleted)
        assertEquals(LessonPlanner.ITEMS_PER_SESSION, completedState.sessionSummary?.itemsCompleted)
        assertEquals(4, updatedWords.size) // FSRS grading is intentionally Stage 1; later stages complete session progress.
        assertTrue(updatedWords.all { it.reps == 1 && it.lastReviewedAt != null && it.dueAtEpochMs > 0 })
        assertTrue(updatedWords.all { it.fsrsState.name.isNotBlank() && it.stability > 0f && it.difficulty in 1f..10f })

        coVerify(exactly = 4) { sentenceCardDao.markUsed(any()) }
        coVerify(exactly = 1) { dailyMetricsRepository.recordSessionCompleted(any(), any()) }
        coVerify(exactly = 1) { dailyMetricsRepository.addListeningSeconds(any(), any()) }
        coVerify(exactly = 1) { dailyMetricsRepository.addSpeakingSeconds(any(), any()) }
    }

    private fun testSession(size: Int): LessonSession {
        val words = (1..size).map { index ->
            WordEntity(id = index.toLong(), rank = index, spanish = "palabra$index", english = "word$index", pos = "noun")
        }
        val items = words.map { word ->
            LessonItem(
                card = SentenceCardEntity(id = word.id, targetWordId = word.id, spanishText = "Palabra ${word.id}.", englishText = "Word ${word.id}.", audioWavPath = ""),
                targetWord = word,
                spanishText = "Palabra ${word.id}.",
                englishText = "Word ${word.id}.",
                grammarNote = "",
                audioWavPath = ""
            )
        }
        return LessonSession(id = "test", items = items, knownWords = words, focusWords = words.take(4))
    }
}
