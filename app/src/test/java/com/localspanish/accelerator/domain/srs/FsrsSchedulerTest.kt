package com.localspanish.accelerator.domain.srs

import com.localspanish.accelerator.data.db.FsrsRating
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.WordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FsrsSchedulerTest {

    private val scheduler = FsrsScheduler()
    private val dayMs = 86_400_000L
    private val minMs = 60_000L

    private fun newWord(
        id: Long = 1L,
        spanish: String = "tener",
        state: FsrsState = FsrsState.NEW,
        stability: Float = 0f,
        difficulty: Float = 5f,
        reps: Int = 0,
        lapses: Int = 0,
        dueAtEpochMs: Long = 0L,
        lastReviewedAt: Long? = null
    ) = WordEntity(
        id = id,
        rank = id.toInt(),
        spanish = spanish,
        english = "to have",
        pos = "verb",
        fsrsState = state,
        stability = stability,
        difficulty = difficulty,
        reps = reps,
        lapses = lapses,
        dueAtEpochMs = dueAtEpochMs,
        lastReviewedAt = lastReviewedAt
    )

    @Test
    fun `new word with Good rating enters Review with FSRS initial stability and difficulty`() {
        val now = 1_700_000_000_000L
        val scheduled = scheduler.schedule(newWord(), FsrsRating.GOOD, now)

        assertEquals(FsrsState.REVIEW, scheduled.fsrsState)
        assertEquals(3.7145f, scheduled.stability, 0.0001f)
        // w[4] - (g - 3) * w[5] with g = 3 -> w[4]
        assertEquals(5.1618f, scheduled.difficulty, 0.0001f)
        assertEquals(1, scheduled.reps)
        assertEquals(0, scheduled.lapses)
        assertTrue(scheduled.dueAtEpochMs > now)
        assertEquals(now, scheduled.lastReviewedAt)
    }

    @Test
    fun `new word rating changes initial stability using FSRS w0 through w3`() {
        val now = 1_700_000_000_000L

        val again = scheduler.schedule(newWord(), FsrsRating.AGAIN, now)
        val hard = scheduler.schedule(newWord(), FsrsRating.HARD, now)
        val good = scheduler.schedule(newWord(), FsrsRating.GOOD, now)
        val easy = scheduler.schedule(newWord(), FsrsRating.EASY, now)

        assertEquals(0.4872f, again.stability, 0.0001f)
        assertEquals(1.4003f, hard.stability, 0.0001f)
        assertEquals(3.7145f, good.stability, 0.0001f)
        assertEquals(13.8206f, easy.stability, 0.0001f)
    }

    @Test
    fun `new word Again and Hard short term scheduling`() {
        val now = 1_700_000_000_000L

        val again = scheduler.schedule(newWord(), FsrsRating.AGAIN, now)
        val hard = scheduler.schedule(newWord(), FsrsRating.HARD, now)

        assertEquals(FsrsState.LEARNING, again.fsrsState)
        assertEquals(now + 1 * minMs, again.dueAtEpochMs)
        assertEquals(FsrsState.LEARNING, hard.fsrsState)
        assertEquals(now + 10 * minMs, hard.dueAtEpochMs)
    }

    @Test
    fun `new word Easy schedules at least two days`() {
        val now = 1_700_000_000_000L
        val scheduled = scheduler.schedule(newWord(), FsrsRating.EASY, now)

        assertEquals(FsrsState.REVIEW, scheduled.fsrsState)
        assertTrue(scheduled.dueAtEpochMs >= now + 2 * dayMs)
    }

    @Test
    fun `Easy schedules at least as far out as Good`() {
        val now = 1_700_000_000_000L
        val good = scheduler.schedule(newWord(), FsrsRating.GOOD, now)
        val easy = scheduler.schedule(newWord(), FsrsRating.EASY, now)

        assertTrue(easy.dueAtEpochMs >= good.dueAtEpochMs)
        assertTrue(easy.stability >= good.stability)
    }

    @Test
    fun `Review Good preserves legality and increments reps without lapse`() {
        val now = 1_700_000_000_000L
        val review = newWord(
            state = FsrsState.REVIEW,
            stability = 10f,
            difficulty = 5f,
            reps = 4,
            lapses = 1,
            dueAtEpochMs = now - dayMs,
            lastReviewedAt = now - dayMs
        )

        val scheduled = scheduler.schedule(review, FsrsRating.GOOD, now)

        assertTrue(scheduled.stability > review.stability)
        assertTrue(scheduled.difficulty in 1f..10f)
        assertEquals(5, scheduled.reps)
        assertEquals(1, scheduled.lapses)
        assertTrue(scheduled.dueAtEpochMs > now)
    }

    @Test
    fun `Review Again increments lapses and shortens stability`() {
        val now = 1_700_000_000_000L
        val review = newWord(
            state = FsrsState.REVIEW,
            stability = 12f,
            difficulty = 5f,
            reps = 8,
            lapses = 2,
            dueAtEpochMs = now - dayMs,
            lastReviewedAt = now - dayMs
        )

        val scheduled = scheduler.schedule(review, FsrsRating.AGAIN, now)

        assertEquals(FsrsState.LEARNING, scheduled.fsrsState)
        assertEquals(3, scheduled.lapses)
        assertEquals(9, scheduled.reps)
        assertEquals(now + 5 * minMs, scheduled.dueAtEpochMs)
        assertTrue(scheduled.stability <= review.stability)
        assertTrue(scheduled.difficulty in 1f..10f)
    }

    @Test
    fun `Hard produces shorter interval than Good which produces shorter interval than Easy`() {
        val now = 1_700_000_000_000L
        val review = newWord(
            state = FsrsState.REVIEW,
            stability = 8f,
            difficulty = 5f,
            reps = 3,
            lastReviewedAt = now - 2 * dayMs,
            dueAtEpochMs = now - dayMs
        )

        val hard = scheduler.schedule(review, FsrsRating.HARD, now)
        val good = scheduler.schedule(review, FsrsRating.GOOD, now)
        val easy = scheduler.schedule(review, FsrsRating.EASY, now)

        assertTrue(hard.dueAtEpochMs <= good.dueAtEpochMs)
        assertTrue(good.dueAtEpochMs <= easy.dueAtEpochMs)
    }

    @Test
    fun `Mastered scheduling can occur after sufficiently long stable interval`() {
        val now = 1_700_000_000_000L
        val review = newWord(
            state = FsrsState.REVIEW,
            stability = 50f,
            difficulty = 3f,
            reps = 10,
            lastReviewedAt = now - 30 * dayMs,
            dueAtEpochMs = now - dayMs
        )

        val scheduled = scheduler.schedule(review, FsrsRating.GOOD, now)

        assertTrue(scheduled.fsrsState == FsrsState.MASTERED || scheduled.dueAtEpochMs - now >= 45 * dayMs)
    }

    @Test
    fun `markAlreadyKnown sets Mastered stability ninety days and future due date`() {
        val now = 1_700_000_000_000L
        val scheduled = scheduler.markAlreadyKnown(newWord(difficulty = 8f), now)

        assertEquals(FsrsState.MASTERED, scheduled.fsrsState)
        assertEquals(90f, scheduled.stability, 0.0001f)
        assertEquals(2.5f, scheduled.difficulty, 0.0001f)
        assertEquals(now + 90L * dayMs, scheduled.dueAtEpochMs)
        assertEquals(now, scheduled.lastReviewedAt)
    }

    @Test
    fun `negative or missing elapsed time does not produce invalid scheduling`() {
        val now = 1_700_000_000_000L
        val review = newWord(
            state = FsrsState.REVIEW,
            stability = 3f,
            difficulty = 5f,
            lastReviewedAt = now + dayMs
        )

        val scheduled = scheduler.schedule(review, FsrsRating.GOOD, now)

        assertTrue(scheduled.stability.isFinite())
        assertTrue(scheduled.difficulty.isFinite())
        assertTrue(scheduled.dueAtEpochMs > now)
    }
}
