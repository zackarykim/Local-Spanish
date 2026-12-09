package com.localspanish.accelerator.domain.text

import com.localspanish.accelerator.data.db.WordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnownWordMatcherTest {

    private fun word(spanish: String) = WordEntity(rank = 1, spanish = spanish, english = "", pos = "")

    @Test
    fun `accent folding matches but enye remains distinct`() {
        assertEquals("niño", KnownWordMatcher.normalizeWord("niño"))
        assertEquals("nino", KnownWordMatcher.normalizeWord("nino"))
        assertFalse(KnownWordMatcher.normalizeWord("niño") == KnownWordMatcher.normalizeWord("nino"))
        assertEquals("casa", KnownWordMatcher.normalizeWord("cása"))
    }

    @Test
    fun `known ratio counts known tokens and extras`() {
        val known = listOf(word("tener"), word("casa"), word("hoy"), word("mucho"))
        val text = "Hoy tengo mucho trabajo en casa." // tengo is inflected; not counted unless provided
        val ratio = KnownWordMatcher.knownRatioPercent(text, known, extraKnownWords = listOf("tengo", "trabajo"))
        assertTrue(ratio >= 50)
    }

    @Test
    fun `phrase variants are recognized`() {
        assertTrue(KnownWordMatcher.containsTarget("El café está cerca.", word("el / la")))
        assertTrue(KnownWordMatcher.containsTarget("Me voy a casa.", word("ir(se)")))
        assertTrue(KnownWordMatcher.containsTarget("Lleva algo por si acaso.", word("por si acaso")))
    }
}
