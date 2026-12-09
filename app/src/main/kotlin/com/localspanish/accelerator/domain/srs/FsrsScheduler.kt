package com.localspanish.accelerator.domain.srs

import com.localspanish.accelerator.data.db.FsrsRating
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.WordEntity
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

class FsrsScheduler(
    private val requestRetention: Double = 0.90
) {
    private val w = doubleArrayOf(
        0.4872, 1.4003, 3.7145, 13.8206,
        5.1618, 1.2298, 0.8975, 0.031,
        1.6474, 0.1367, 1.0461, 2.1072,
        0.0793, 0.3246, 1.587, 0.2272, 2.8755
    )

    private val dayMs = 86_400_000L
    private val minMs = 60_000L

    fun schedule(
        word: WordEntity,
        rating: FsrsRating,
        nowMs: Long = System.currentTimeMillis()
    ): WordEntity {
        val g = rating.value
        val elapsedDays = if (word.lastReviewedAt != null && word.lastReviewedAt > 0L) {
            max(0.0, (nowMs - word.lastReviewedAt).toDouble() / dayMs)
        } else 0.0

        val newDifficulty: Float
        val newStability: Float
        val newState: FsrsState
        val nextDueMs: Long
        // Mastery is sticky: once a word is mastered it stays mastered on a
        // successful review and only a genuine lapse (Again) demotes it.
        val wasMastered = word.fsrsState == FsrsState.MASTERED && rating != FsrsRating.AGAIN
        val newLapses = if (rating == FsrsRating.AGAIN && word.fsrsState != FsrsState.NEW) {
            word.lapses + 1
        } else word.lapses

        if (word.fsrsState == FsrsState.NEW) {
            newDifficulty = clampDifficulty(w[4] - (g - 3) * w[5])
            newStability = max(0.1, w[g - 1]).toFloat()
            when (rating) {
                FsrsRating.AGAIN -> {
                    newState = FsrsState.LEARNING
                    nextDueMs = nowMs + 1 * minMs
                }
                FsrsRating.HARD -> {
                    newState = FsrsState.LEARNING
                    nextDueMs = nowMs + 10 * minMs
                }
                FsrsRating.GOOD -> {
                    newState = FsrsState.REVIEW
                    nextDueMs = nowMs + intervalDays(newStability.toDouble()) * dayMs
                }
                FsrsRating.EASY -> {
                    newState = FsrsState.REVIEW
                    nextDueMs = nowMs + max(2L, intervalDays(newStability.toDouble())) * dayMs
                }
            }
        } else {
            val d = word.difficulty.toDouble()
            val s = max(0.1, word.stability.toDouble())
            val retrievability = (1.0 + elapsedDays / (9.0 * s)).pow(-1.0)

            val rawD = d - w[6] * (g - 3)
            newDifficulty = clampDifficulty(w[7] * w[4] + (1.0 - w[7]) * rawD)

            if (rating == FsrsRating.AGAIN) {
                val forgetStability = w[11] *
                    newDifficulty.toDouble().pow(-w[12]) *
                    ((s + 1.0).pow(w[13]) - 1.0) *
                    exp((1.0 - retrievability) * w[14])
                newStability = max(0.1, min(s, forgetStability)).toFloat()
                newState = FsrsState.LEARNING
                nextDueMs = nowMs + 5 * minMs
            } else {
                val hardPenalty = if (rating == FsrsRating.HARD) w[15] else 1.0
                val easyBonus = if (rating == FsrsRating.EASY) w[16] else 1.0
                val recallStability = s * (
                    1.0 + exp(w[8]) *
                        (11.0 - newDifficulty) *
                        s.pow(-w[9]) *
                        (exp((1.0 - retrievability) * w[10]) - 1.0) *
                        hardPenalty *
                        easyBonus
                )
                newStability = max(0.1, recallStability).toFloat()
                val days = intervalDays(newStability.toDouble())
                newState = if (wasMastered) FsrsState.MASTERED else if (days >= 45L) FsrsState.MASTERED else FsrsState.REVIEW
                nextDueMs = nowMs + days * dayMs
            }
        }

        return word.copy(
            fsrsState = newState,
            stability = newStability,
            difficulty = newDifficulty,
            reps = word.reps + 1,
            lapses = newLapses,
            dueAtEpochMs = nextDueMs,
            lastReviewedAt = nowMs
        )
    }

    fun markAlreadyKnown(
        word: WordEntity,
        nowMs: Long = System.currentTimeMillis()
    ): WordEntity {
        return word.copy(
            fsrsState = FsrsState.MASTERED,
            stability = 90f,
            difficulty = 2.5f,
            dueAtEpochMs = nowMs + 90L * dayMs,
            lastReviewedAt = nowMs
        )
    }

    private fun intervalDays(stability: Double): Long {
        val factor = 9.0 * (1.0 / requestRetention - 1.0)
        return max(1L, round(stability * factor).toLong())
    }

    private fun clampDifficulty(d: Double): Float = min(10.0, max(1.0, d)).toFloat()
}
