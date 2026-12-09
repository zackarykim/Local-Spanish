package com.localspanish.accelerator.domain.lesson

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClozeBuilderTest {
    @Test
    fun `masks target word and provides three locally generated options`() {
        val challenge = ClozeBuilder.create(
            spanishText = "No tengo tiempo hoy por la tarde.",
            targetWordSpanish = "tener",
            candidatePool = listOf("hacer", "poder", "aunque", "casa", "tiempo")
        )

        assertTrue(challenge.maskedSpanish.contains("____"))
        assertEquals(3, challenge.options.size)
        assertTrue(challenge.options.any { ClozeValidator.normalizeAnswer(it) == ClozeValidator.normalizeAnswer(challenge.answer) })
        assertTrue(challenge.options.distinctBy { ClozeValidator.normalizeAnswer(it) }.size == 3)
        assertNotEquals(challenge.originalSpanish, challenge.maskedSpanish)
    }

    @Test
    fun `prefers blanking connectors`() {
        val challenge = ClozeBuilder.create(
            spanishText = "Voy a salir aunque esté lloviendo.",
            targetWordSpanish = "aunque",
            candidatePool = listOf("porque", "mientras", "entonces")
        )

        assertTrue(challenge.maskedSpanish.contains("____"))
        assertEquals("aunque", challenge.answer.lowercase())
        assertTrue(challenge.isCorrect("aunque"))
        assertTrue(!challenge.isCorrect("porque"))
    }

    @Test
    fun `masks phrase por si acaso`() {
        val challenge = ClozeBuilder.create(
            spanishText = "Lleva una chaqueta por si acaso hace frío.",
            targetWordSpanish = "por si acaso",
            candidatePool = listOf("porque", "por ejemplo", "tal vez")
        )
        assertTrue(challenge.maskedSpanish.contains("____"))
        assertEquals("por si acaso", challenge.answer.lowercase())
    }

    @Test
    fun `falls back to a key word when target not literal`() {
        val challenge = ClozeBuilder.create(
            spanishText = "No puedo llegar temprano por el tráfico.",
            targetWordSpanish = "poder",
            candidatePool = listOf("hacer", "tener", "aunque")
        )
        assertTrue(challenge.maskedSpanish.contains("____"))
        assertTrue(challenge.answer.isNotBlank())
    }

    @Test
    fun `answers ignore accents case and outer punctuation`() {
        assertTrue(ClozeValidator.isCorrect("¿AUNQUE?", "aunque"))
        assertTrue(ClozeValidator.isCorrect("día", "dia"))
        assertTrue(ClozeValidator.isCorrect("por si acaso.", "por si acaso"))
    }
}
