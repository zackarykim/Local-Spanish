package com.localspanish.accelerator.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmOutputParserTest {

    @Test
    fun `parses generated sentences with required and optional fields`() {
        val raw = """
            ```json
            {
              "sentences": [
                {
                  "spanish": "No tengo tiempo hoy.",
                  "english": "I don't have time today.",
                  "grammarNote": "tener + no",
                  "knownRatioPercent": 91,
                  "targetWordUsed": true,
                  "extraIgnored": "ok"
                }
              ]
            }
            ```
        """.trimIndent()

        val result = LlmOutputParser.parseSentences(raw)
        assertEquals(1, result.size)
        assertEquals("No tengo tiempo hoy.", result[0].spanish)
        assertEquals("I don't have time today.", result[0].english)
        assertEquals("tener + no", result[0].grammarNote)
        assertEquals(91, result[0].knownRatioPercent)
        assertEquals(true, result[0].targetWordUsed)
    }

    @Test
    fun `rejects missing or wrongly typed required fields`() {
        assertThrows(MalformedAiOutputException::class.java) {
            LlmOutputParser.parseSentences("{\"sentences\":[{\"spanish\":\"Hola\"}]}")
        }
        assertThrows(MalformedAiOutputException::class.java) {
            LlmOutputParser.parseSentences("{\"sentences\":[{\"spanish\":\"Hola\",\"english\":4}]}")
        }
        assertThrows(MalformedAiOutputException::class.java) {
            LlmOutputParser.parseSentences("{\"sentences\":[]}")
        }
    }

    @Test
    fun `parses podcast script and normalizes speakers`() {
        val raw = """
            {
              "title": "Un café sencillo",
              "topicTag": "everyday",
              "estimatedDurationMinutes": 3.0,
              "knownRatioPercent": 88,
              "segments": [
                {"speaker":"F","spanishText":"Buenos días.","englishText":"Good morning."},
                {"speaker":"male","spanishText":"¿Qué vas a hacer hoy?","englishText":"What are you going to do today?"}
              ]
            }
        """.trimIndent()

        val script = LlmOutputParser.parsePodcastScript(raw)
        assertEquals("Un café sencillo", script.title)
        assertEquals("everyday", script.topicTag)
        assertEquals(2, script.segments.size)
        assertEquals("speaker_a", script.segments[0].speaker)
        assertEquals("speaker_b", script.segments[1].speaker)
        assertEquals(3.0, script.estimatedDurationMinutes ?: 0.0, 0.001)
    }

    @Test
    fun `parses story roles narrator and speakers`() {
        val raw = """
            {"title":"El misterio del wifi","segments":[
              {"role":"narrator","spanish":"Era una tarde tranquila.","english":"It was a quiet afternoon."},
              {"role":"speaker_a","spanish":"¿Dónde está el wifi?","english":"Where is the wifi?"},
              {"role":"speaker_b","spanish":"No lo sé, pero lo busco.","english":"I don't know, but I'll look for it."}
            ]}
        """.trimIndent()
        val script = LlmOutputParser.parsePodcastScript(raw)
        assertEquals(3, script.segments.size)
        assertEquals("narrator", script.segments[0].speaker)
        assertEquals("speaker_a", script.segments[1].speaker)
        assertEquals("speaker_b", script.segments[2].speaker)
        assertEquals("It was a quiet afternoon.", script.segments[0].englishText)
    }

    @Test
    fun `parses tutor reply with optional recast`() {
        val raw = """
            {
              "replySpanish": "Sí, ¿qué necesitas? Puedo ayudarte.",
              "correctionSpanish": "Sí, ¿qué necesitas?",
              "explanationShort": "Remove the duplicated question.",
              "englishGloss": "Yes, what do you need? I can help."
            }
        """.trimIndent()

        val reply = LlmOutputParser.parseTutorReply(raw)
        assertEquals("Sí, ¿qué necesitas? Puedo ayudarte.", reply.replySpanish)
        assertEquals("Sí, ¿qué necesitas?", reply.correctionSpanish)
        assertEquals("Remove the duplicated question.", reply.explanationShort)
    }

    @Test
    fun `rejects tutor replies longer than two sentences`() {
        val raw = "{\"replySpanish\":\"Uno. Dos. Tres.\"}"
        assertThrows(MalformedAiOutputException::class.java) { LlmOutputParser.parseTutorReply(raw) }
    }

    @Test
    fun `parses one-sentence micro-response question and word definition`() {
        val question = LlmOutputParser.parseMicroResponseQuestion(
            "{\"questionSpanish\":\"¿Qué vas a hacer hoy?\",\"englishGloss\":\"What are you going to do today?\"}"
        )
        assertEquals("¿Qué vas a hacer hoy?", question.questionSpanish)

        val definition = LlmOutputParser.parseWordDefinition(
            """
            ```json
            {"word":"aunque","english":"although","exampleSpanish":"Voy a salir aunque llueva.","exampleEnglish":"I'm going out even though it rains."}
            ```
            """.trimIndent()
        )
        assertEquals("aunque", definition.word)
        assertEquals("although", definition.english)
    }

    @Test
    fun `rejects multi sentence or non question micro response prompts`() {
        assertThrows(MalformedAiOutputException::class.java) {
            LlmOutputParser.parseMicroResponseQuestion("{\"questionSpanish\":\"Uno. Dos?\"}")
        }
        assertThrows(MalformedAiOutputException::class.java) {
            LlmOutputParser.parseMicroResponseQuestion("{\"questionSpanish\":\"Hoy practicas.\"}")
        }
    }

    @Test
    fun `podcast parser removes repeated dialogue lines and keeps hosts alternating`() {
        val raw = """
            {
              "title": "Repetición",
              "topicTag": "everyday",
              "segments": [
                {"speaker":"female","spanishText":"Entonces qué es lo que necesitas","englishText":"So what do you need?"},
                {"speaker":"male","spanishText":"Tengo que tener un lugar.","englishText":"I have to have a place."},
                {"speaker":"female","spanishText":"Entonces qué es lo que necesitas","englishText":"So what do you need?"},
                {"speaker":"male","spanishText":"Tengo que tener un lugar.","englishText":"I have to have a place."},
                {"speaker":"female","spanishText":"Podemos empezar mañana temprano.","englishText":"We can start early tomorrow."},
                {"speaker":"male","spanishText":"Perfecto, nos vemos entonces.","englishText":"Perfect, see you then."}
              ]
            }
        """.trimIndent()

        val script = LlmOutputParser.parsePodcastScript(raw)
        assertEquals(4, script.segments.size)
        script.segments.zipWithNext().forEach { (first, second) ->
            assertTrue(
                "Expected alternating hosts but found ${first.speaker} then ${second.speaker}",
                first.speaker != second.speaker
            )
        }
    }
}
