package com.localspanish.accelerator.domain.lesson

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowingDiffTest {
    @Test
    fun `matched missed off and extra words are distinguished`() {
        val result = ShadowingDiff.diff(
            targetSpanish = "No tengo tiempo.",
            spokenTranscript = "No tienes tiempo extra."
        )

        val no = result.wordDiffs.first { it.targetWord == "No" }
        val tengo = result.wordDiffs.first { it.targetWord == "tengo" }
        val tiempo = result.wordDiffs.first { it.targetWord == "tiempo" }

        assertEquals(ShadowingWordStatus.MATCHED, no.status)
        assertEquals(ShadowingWordStatus.OFF, tengo.status)
        assertEquals(ShadowingWordStatus.MATCHED, tiempo.status)
        assertTrue(result.extraSpokenWords.any { it.equals("extra", ignoreCase = true) })
    }

    @Test
    fun `missed target words are flagged and accuracy is target based`() {
        val result = ShadowingDiff.diff("Uno dos tres cuatro.", "Uno tres")
        assertEquals(4, result.targetWords.size)
        assertEquals(2, result.matchedCount)
        assertEquals(2, result.missedCount)
        assertEquals(0, result.offCount)
        assertEquals(50, result.accuracyPercent)
    }

    @Test
    fun `accents punctuation and case are normalized`() {
        val result = ShadowingDiff.diff("Día.", "dia")
        assertEquals(1, result.matchedCount)
        assertEquals(100, result.accuracyPercent)
    }
}
