package com.localspanish.accelerator.domain.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceChunkerTest {
    @Test
    fun `splits Spanish sentence chunks on punctuation`() {
        val input = "¿Qué vas a hacer hoy? Bueno. ¡Ayúdame!"
        val chunks = SentenceChunker.splitSentenceChunks(input)
        assertEquals(listOf("¿Qué vas a hacer hoy?", "Bueno.", "¡Ayúdame!"), chunks)
    }

    @Test
    fun `one sentence stays one chunk`() {
        assertEquals(listOf("No tengo tiempo."), SentenceChunker.splitSentenceChunks("No tengo tiempo."))
        assertEquals(listOf("No tengo tiempo"), SentenceChunker.splitSentenceChunks("No tengo tiempo"))
    }

    @Test
    fun `sentence 1 can stream while sentence 2 finishes`() {
        val chunks = SentenceChunker.splitSentenceChunks("Sí, puedo. ¿Qué necesitas?")
        assertEquals(2, chunks.size)
        assertEquals("Sí, puedo.", chunks[0])
        assertEquals("¿Qué necesitas?", chunks[1])
    }

    @Test
    fun `blank output returns no chunks`() {
        assertTrue(SentenceChunker.splitSentenceChunks("   ").isEmpty())
    }
}
