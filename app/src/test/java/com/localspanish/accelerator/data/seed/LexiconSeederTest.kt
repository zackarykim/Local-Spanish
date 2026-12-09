package com.localspanish.accelerator.data.seed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LexiconSeederTest {

    @Test
    fun `bundled lexicon has exactly 1000 unique ranked words and starter sentences for ranks 1 through 50`() {
        val seedFile = File("src/main/res/raw/spanish_top_1000.json")
            .takeIf { it.isFile }
            ?: File("app/src/main/res/raw/spanish_top_1000.json")

        val raw = seedFile.readText(Charsets.UTF_8)
        val seed = LexiconSeeder.parse(raw)

        assertEquals(1, seed.version)
        assertEquals(1000, seed.words.size)
        assertEquals((1..1000).toList(), seed.words.map { it.rank })
        assertEquals(seed.words.size, seed.words.map { it.spanish.lowercase().trim() }.distinct().size)
        assertTrue(seed.words.all { it.spanish.isNotBlank() })
        assertTrue(seed.words.all { it.english.isNotBlank() })
        assertTrue(seed.words.all { it.pos.isNotBlank() })

        val first50 = seed.words.sortedBy { it.rank }.take(50)
        assertTrue(first50.all { it.starterSentences.isNotEmpty() })
        assertTrue(first50.all { word -> word.starterSentences.all { it.es.isNotBlank() && it.en.isNotBlank() } })

        val spanish = seed.words.map { it.spanish.lowercase() }
        val required = listOf("aunque", "mientras", "entonces", "o sea", "por si acaso", "tener", "hacer", "poder")
        for (word in required) assertTrue("Missing required word: $word", word in spanish)
    }
}
