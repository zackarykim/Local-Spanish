package com.localspanish.accelerator.domain.ai

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

class MalformedAiOutputException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

object JsonPayload {

    /** Removes Qwen/Gemma style reasoning blocks such as `<think>...</think>`. */
    fun stripReasoningBlocks(raw: String): String {
        var text = raw
        // Paired blocks first, including multi-line content.
        text = Regex("(?is)<\\s*(think|thinking|analysis|reasoning)\\s*>[\\s\\S]*?<\\s*/\\s*\\1\\s*>")
            .replace(text, " ")
        // Unterminated block: drop everything from the opening tag onward.
        text = Regex("(?is)<\\s*(think|thinking|analysis|reasoning)\\s*>[\\s\\S]*$")
            .replace(text, " ")
        // Stray opening/closing tags.
        text = Regex("(?i)<\\s*/?\\s*(think|thinking|analysis|reasoning)\\s*>").replace(text, " ")
        return text.trim()
    }

    fun stripMarkdownFences(raw: String): String {
        var text = stripReasoningBlocks(raw).trim()
        if (text.isEmpty()) return text

        // Remove a wrapping markdown fence: ```json ... ``` or ``` ... ```.
        val fenceStart = Regex("^```[a-zA-Z0-9_-]*\\s*\\n?").find(text)
        if (fenceStart != null) {
            text = text.substring(fenceStart.range.last + 1)
            val fenceEnd = text.lastIndexOf("```")
            if (fenceEnd >= 0) {
                text = text.substring(0, fenceEnd)
            }
            text = text.trim()
        }

        // If the model emitted prose plus a fenced block, prefer the fenced payload.
        val embeddedFence = Regex("```(?:json|JSON)?\\s*\\n?([\\s\\S]*?)```").find(text)
        if (embeddedFence != null && !text.trimStart().startsWith("{")) {
            text = embeddedFence.groupValues[1].trim()
        }

        return text.trim()
    }

    /**
     * Best-effort natural-language text from a model response. Strips reasoning blocks,
     * markdown fences, JSON keys/braces and list/label noise so plain Spanish prose can be
     * used even when small models refuse to emit strict JSON.
     */
    fun cleanPlainText(raw: String): String {
        var text = stripMarkdownFences(raw).trim()
        if (text.isEmpty()) return ""

        if (text.startsWith("{")) {
            val salvaged = Regex("\"(?:questionSpanish|replySpanish|spanish|text)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
                .find(text)
                ?.groupValues
                ?.getOrNull(1)
            text = salvaged?.let {
                it.replace("\\n", " ").replace("\\t", " ").replace("\\\"", "\"").replace("\\\\", "\\")
            }.orEmpty()
        }

        return text
            .replace(Regex("(?im)^\\s*(?:json|answer|response|reply|pregunta|respuesta)\\s*[:\\-]\\s*"), "")
            .replace(Regex("(?im)^\\s*(?:[-*•]|\\d+[.)])\\s*"), "")
            .replace(Regex("[`*_#>{}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('"', '\'', '“', '”')
    }

    /**
     * Finds the outermost `{...}` payload, skipping over prose and braces inside JSON strings.
     */
    fun extractOutermostObject(raw: String): String {
        val text = stripMarkdownFences(raw)
        val start = text.indexOf('{')
        if (start < 0) throw MalformedAiOutputException("No JSON object found in model output")

        var depth = 0
        var inString = false
        var escaped = false

        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }

            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return text.substring(start, i + 1)
                    }
                    if (depth < 0) throw MalformedAiOutputException("Unbalanced braces in JSON object")
                }
            }
        }

        throw MalformedAiOutputException("Unclosed JSON object in model output")
    }

    fun parseOutermostObject(raw: String): JsonObject {
        val payload = extractOutermostObject(raw)
        return try {
            val element = JsonParser.parseString(payload)
            if (!element.isJsonObject) throw MalformedAiOutputException("Root JSON value is not an object")
            element.asJsonObject
        } catch (e: MalformedAiOutputException) {
            throw e
        } catch (e: Exception) {
            throw MalformedAiOutputException("Malformed JSON object in model output: ${e.message}", e)
        }
    }

    fun requireObject(root: JsonObject, name: String): JsonObject {
        val value = root.get(name)
        if (value == null || value.isJsonNull || !value.isJsonObject) {
            throw MalformedAiOutputException("Missing or non-object required field '$name'")
        }
        return value.asJsonObject
    }

    fun requireArray(root: JsonObject, name: String): JsonArray {
        val value = root.get(name)
        if (value == null || value.isJsonNull || !value.isJsonArray) {
            throw MalformedAiOutputException("Missing or non-array required field '$name'")
        }
        return value.asJsonArray
    }

    fun requireString(root: JsonObject, name: String, allowBlank: Boolean = false): String {
        val value = root.get(name)
        if (value == null || value.isJsonNull || !value.isJsonPrimitive || !value.asJsonPrimitive.isString) {
            throw MalformedAiOutputException("Missing or non-string required field '$name'")
        }
        val text = value.asString
        if (!allowBlank && text.isBlank()) throw MalformedAiOutputException("Required field '$name' is blank")
        return text
    }

    fun optionalString(root: JsonObject, name: String): String? {
        val value: JsonElement = root.get(name) ?: return null
        if (value.isJsonNull) return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) {
            throw MalformedAiOutputException("Optional field '$name' must be a string or null")
        }
        return value.asString
    }

    fun optionalBoolean(root: JsonObject, name: String): Boolean? {
        val value: JsonElement = root.get(name) ?: return null
        if (value.isJsonNull) return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) {
            throw MalformedAiOutputException("Optional field '$name' must be a boolean or null")
        }
        return value.asBoolean
    }

    fun optionalNumber(root: JsonObject, name: String): Double? {
        val value: JsonElement = root.get(name) ?: return null
        if (value.isJsonNull) return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) {
            throw MalformedAiOutputException("Optional field '$name' must be a number or null")
        }
        val number = try {
            value.asDouble
        } catch (e: NumberFormatException) {
            throw MalformedAiOutputException("Optional field '$name' is not a valid number", e)
        }
        if (!number.isFinite()) throw MalformedAiOutputException("Optional field '$name' is not finite")
        return number
    }

    fun requireStringIn(root: JsonObject, name: String, allowed: Set<String>, normalize: Boolean = true): String {
        val raw = requireString(root, name)
        val candidate = if (normalize) raw.trim().lowercase() else raw
        if (candidate !in allowed) {
            throw MalformedAiOutputException("Field '$name' must be one of ${allowed.joinToString()}, got '$raw'")
        }
        return candidate
    }
}
