package com.localspanish.accelerator.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonPayloadTest {

    @Test
    fun `strips markdown json fences`() {
        val raw = """
            Here you go:
            ```json
            {"sentences":[{"spanish":"Hola.","english":"Hello."}]}
            ```
        """.trimIndent()

        val payload = JsonPayload.parseOutermostObject(raw)
        assertEquals(1, payload.getAsJsonArray("sentences").size())
    }

    @Test
    fun `extracts outermost object and ignores braces inside strings`() {
        val raw = "prefix {\"text\":\"a } { b\",\"nested\":{\"x\":1}} suffix }"
        val payload = JsonPayload.parseOutermostObject(raw)
        assertEquals("a } { b", payload.get("text").asString)
        assertEquals(1, payload.getAsJsonObject("nested").get("x").asInt)
    }

    @Test
    fun `rejects malformed json`() {
        assertThrows(MalformedAiOutputException::class.java) {
            JsonPayload.parseOutermostObject("```json\n{\"a\":}\n```")
        }
    }

    @Test
    fun `rejects missing required string and wrong types`() {
        val root = JsonPayload.parseOutermostObject("{\"a\": 4, \"b\": \"\"}")
        assertThrows(MalformedAiOutputException::class.java) { JsonPayload.requireString(root, "a") }
        assertThrows(MalformedAiOutputException::class.java) { JsonPayload.requireString(root, "missing") }
        assertThrows(MalformedAiOutputException::class.java) { JsonPayload.requireString(root, "b", allowBlank = false) }
    }

    @Test
    fun `optional fields accept null and reject wrong types`() {
        val root = JsonPayload.parseOutermostObject("{\"a\":null,\"b\":\"x\",\"c\":3}")
        assertEquals(null, JsonPayload.optionalString(root, "a"))
        assertEquals("x", JsonPayload.optionalString(root, "b"))
        assertThrows(MalformedAiOutputException::class.java) { JsonPayload.optionalString(root, "c") }
        assertEquals(null, JsonPayload.optionalNumber(root, "missing"))
    }
}
