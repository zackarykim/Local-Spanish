package com.localspanish.accelerator.domain.ai

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.roundToInt

object LlmOutputParser {

    fun parseSentences(raw: String): List<GeneratedSentenceDto> {
        val root = JsonPayload.parseOutermostObject(raw)
        val array = JsonPayload.requireArray(root, "sentences")
        if (array.size() == 0) throw MalformedAiOutputException("Required array 'sentences' is empty")
        return parseSentenceArray(array)
    }

    private fun parseSentenceArray(array: JsonArray): List<GeneratedSentenceDto> {
        val out = mutableListOf<GeneratedSentenceDto>()
        for ((index, element) in array.withIndex()) {
            if (!element.isJsonObject) throw MalformedAiOutputException("sentences[$index] must be an object")
            val item = element.asJsonObject
            val spanish = JsonPayload.requireString(item, "spanish")
            val english = JsonPayload.requireString(item, "english")
            val grammarNote = JsonPayload.optionalString(item, "grammarNote").orEmpty()
            val knownRatio = JsonPayload.optionalNumber(item, "knownRatioPercent")?.let { value ->
                if (value < 0.0 || value > 100.0) throw MalformedAiOutputException("knownRatioPercent out of range")
                value.roundToInt()
            }
            val targetWordUsed = JsonPayload.optionalBoolean(item, "targetWordUsed")
            out.add(
                GeneratedSentenceDto(
                    spanish = spanish.trim(),
                    english = english.trim(),
                    grammarNote = grammarNote.trim(),
                    knownRatioPercent = knownRatio,
                    targetWordUsed = targetWordUsed
                )
            )
        }
        return out
    }

    fun parsePodcastScript(raw: String): PodcastScriptDto {
        val root = JsonPayload.parseOutermostObject(raw)
        val title = JsonPayload.requireString(root, "title").trim()
        // Stories don't require a topic tag; default to the title's tag later.
        val topicTag = JsonPayload.optionalString(root, "topicTag")?.trim().orEmpty()
        val segmentsArray = JsonPayload.requireArray(root, "segments")
        if (segmentsArray.size() == 0) throw MalformedAiOutputException("Required array 'segments' is empty")

        val segments = mutableListOf<PodcastSegmentDto>()
        for ((index, element) in segmentsArray.withIndex()) {
            if (!element.isJsonObject) throw MalformedAiOutputException("segments[$index] must be an object")
            val item: JsonObject = element.asJsonObject
            val roleRaw = (JsonPayload.optionalString(item, "role")
                ?: JsonPayload.optionalString(item, "speaker") ?: "").trim().lowercase()
            val speaker = when (roleRaw) {
                "narrator", "narrador", "narrative", "host_narrator" -> "narrator"
                "speaker_a", "speaker a", "host_a", "a", "female", "f", "woman", "speaker1", "host_female" -> "speaker_a"
                "speaker_b", "speaker b", "host_b", "b", "male", "m", "man", "speaker2", "host_male" -> "speaker_b"
                else -> if (index % 2 == 0) "speaker_a" else "speaker_b"
            }
            val spanishRaw = JsonPayload.optionalString(item, "spanish")
                ?: JsonPayload.optionalString(item, "spanishText")
                ?: throw MalformedAiOutputException("segments[$index] requires 'spanish'")
            val englishRaw = JsonPayload.optionalString(item, "english")
                ?: JsonPayload.optionalString(item, "englishText")
                ?: ""
            val spanishText = sanitizePodcastLine(spanishRaw)
            val englishText = sanitizePodcastLine(englishRaw)
            val startMs = JsonPayload.optionalNumber(item, "startMs")?.toLong()
            val endMs = JsonPayload.optionalNumber(item, "endMs")?.toLong()
            if (startMs != null && startMs < 0) throw MalformedAiOutputException("startMs must be non-negative")
            if (endMs != null && endMs < 0) throw MalformedAiOutputException("endMs must be non-negative")
            if (startMs != null && endMs != null && endMs < startMs) {
                throw MalformedAiOutputException("endMs must not precede startMs")
            }
            if (spanishText.isBlank()) continue
            segments.add(
                PodcastSegmentDto(
                    speaker = speaker,
                    spanishText = spanishText,
                    englishText = englishText,
                    startMs = startMs,
                    endMs = endMs
                )
            )
        }

        // Duration is optional metadata: accept plausible values, otherwise drop
        // it rather than failing an otherwise good long script.
        val estimatedDurationMinutes = JsonPayload.optionalNumber(root, "estimatedDurationMinutes")
            ?.takeIf { it in 1.0..12.0 }
        val knownRatioPercent = JsonPayload.optionalNumber(root, "knownRatioPercent")?.let { value ->
            if (value < 0.0 || value > 100.0) throw MalformedAiOutputException("knownRatioPercent out of range")
            value.roundToInt()
        }

        val deduped = dedupePodcastSegments(segments)
        if (deduped.isEmpty()) {
            throw MalformedAiOutputException("Podcast script contained no usable dialogue turns")
        }

        return PodcastScriptDto(
            title = title,
            topicTag = topicTag,
            segments = deduped,
            estimatedDurationMinutes = estimatedDurationMinutes,
            knownRatioPercent = knownRatioPercent
        )
    }

    /**
     * Small local models sometimes repeat the same line back-to-back or echo a
     * line from the previous turn. Drop exact/near duplicates and keep the two
     * hosts alternating so the episode stays natural.
     */
    private fun dedupePodcastSegments(input: List<PodcastSegmentDto>): List<PodcastSegmentDto> {
        if (input.size < 2) return input
        val kept = mutableListOf<PodcastSegmentDto>()
        val recentKeys = ArrayDeque<String>()
        for (segment in input) {
            val key = normalizePodcastLine(segment.spanishText)
            if (key.isBlank()) continue
            val duplicate = recentKeys.any { previous -> previous == key || similarPodcastLine(previous, key) }
            if (duplicate) continue

            val flipped = when (segment.speaker) {
                "speaker_a" -> "speaker_b"
                "speaker_b" -> "speaker_a"
                "female" -> "male"
                "male" -> "female"
                else -> segment.speaker // narrator may speak twice in a row
            }
            val adjusted = if (kept.isNotEmpty() && kept.last().speaker == segment.speaker && flipped != segment.speaker) {
                segment.copy(speaker = flipped)
            } else {
                segment
            }
            kept.add(adjusted)
            recentKeys.addLast(key)
            while (recentKeys.size > 2) recentKeys.removeFirst()
        }
        return kept
    }

    /**
     * Guardrail for podcast lines: strips speaker prefixes, markdown, stage
     * directions like "[música]" or "(risas)", and clamps runaway text.
     */
    private fun sanitizePodcastLine(raw: String): String =
        raw.trim()
            .replace(Regex("^\\s*(female|male|speaker\\s*[12]|host\\s*[12]|mujer|hombre)\\s*[:\\-]\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("\\*+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(400)

    private fun normalizePodcastLine(text: String): String =
        text.lowercase()
            .replace(Regex("[áàäâã]"), "a")
            .replace(Regex("[éèëê]"), "e")
            .replace(Regex("[íìïî]"), "i")
            .replace(Regex("[óòöôõ]"), "o")
            .replace(Regex("[úùüû]"), "u")
            .replace(Regex("[^a-z0-9ñ ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun similarPodcastLine(a: String, b: String): Boolean {
        if (a.length < 10 || b.length < 10) return a == b
        val aWords = a.split(' ').filter { it.length > 3 }.toSet()
        val bWords = b.split(' ').filter { it.length > 3 }.toSet()
        if (aWords.isEmpty() || bWords.isEmpty()) return false
        val overlap = aWords.intersect(bWords).size.toDouble() / maxOf(aWords.size, bWords.size)
        return overlap >= 0.9
    }

    fun parseMicroResponseQuestion(raw: String): MicroResponseQuestionDto {
        val root = JsonPayload.parseOutermostObject(raw)
        val questionSpanish = JsonPayload.requireString(root, "questionSpanish").trim()
        val sentenceCount = Regex("[.!?。！？]+").findAll(questionSpanish).count().let { if (it == 0) 1 else it }
        if (sentenceCount > 1) throw MalformedAiOutputException("questionSpanish must contain exactly one sentence")
        if (!questionSpanish.trimEnd().endsWith("?") && !questionSpanish.trimEnd().endsWith("？")) {
            throw MalformedAiOutputException("questionSpanish must be a question")
        }
        return MicroResponseQuestionDto(
            questionSpanish = questionSpanish,
            englishGloss = JsonPayload.optionalString(root, "englishGloss")?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * Small models (Qwen 3 0.6B, Gemma 3 270M) frequently answer micro-questions with a
     * plain Spanish sentence instead of JSON. Accept that text rather than failing the
     * whole Stage 4 item; only use the deterministic template when output is empty.
     */
    fun parseMicroResponseQuestionLenient(raw: String, fallbackWord: String): MicroResponseQuestionDto {
        try {
            return parseMicroResponseQuestion(raw)
        } catch (_: MalformedAiOutputException) {
            // Fall through to the plain-text path below.
        }

        val cleaned = JsonPayload.cleanPlainText(raw)
        if (cleaned.isBlank()) return deterministicMicroQuestion(fallbackWord)

        val question = toSingleQuestion(cleaned) ?: return deterministicMicroQuestion(fallbackWord)
        return MicroResponseQuestionDto(
            questionSpanish = question,
            englishGloss = "Answer in one or two short Spanish sentences."
        )
    }

    /**
     * Accepts a clean spoken reply when a small model ignores the JSON schema. The
     * caller still gets a useful tutor turn with an English hint instead of an error.
     */
    fun parseTutorReplyLenient(raw: String): TutorReplyDto {
        try {
            return parseTutorReply(raw)
        } catch (_: MalformedAiOutputException) {
            // Fall through to the plain-text path below.
        }

        val cleaned = JsonPayload.cleanPlainText(raw)
        if (cleaned.isBlank()) {
            return TutorReplyDto(
                replySpanish = "Muy bien. Cuéntame un poco más, por favor.",
                correctionSpanish = null,
                explanationShort = "Keep going in Spanish.",
                englishGloss = "Great. Tell me a little more, please."
            )
        }

        val reply = firstSentences(cleaned, 2).take(220).trim()
        if (reply.isBlank()) {
            return TutorReplyDto(
                replySpanish = "Muy bien. Cuéntame un poco más, por favor.",
                englishGloss = "Great. Tell me a little more, please."
            )
        }

        return TutorReplyDto(
            replySpanish = reply,
            correctionSpanish = null,
            explanationShort = "Reply in Spanish in one or two short sentences.",
            englishGloss = "Keep your reply short and natural."
        )
    }

    private fun deterministicMicroQuestion(fallbackWord: String): MicroResponseQuestionDto {
        val word = fallbackWord.trim()
        return if (word.isEmpty()) {
            MicroResponseQuestionDto(
                questionSpanish = "¿Qué hiciste hoy?",
                englishGloss = "What did you do today?"
            )
        } else {
            MicroResponseQuestionDto(
                questionSpanish = "¿Puedes usar \"$word\" en una frase corta?",
                englishGloss = "Can you use “$word” in a short sentence?"
            )
        }
    }

    private fun toSingleQuestion(text: String): String? {
        val questionMark = text.indexOf('?')
        val candidate = if (questionMark >= 0) {
            text.substring(0, questionMark + 1)
        } else {
            val first = firstSentences(text, 1).trimEnd('.', '!', '¡', '¿').trim()
            if (first.isEmpty()) return null
            "$first?"
        }
        val normalized = candidate
            .replace(Regex("^[\\s\\-*•\\d.)]+"), "")
            .trim()
        return normalized.takeIf { it.isNotBlank() && it.length <= 180 }
    }

    private fun firstSentences(text: String, max: Int): String {
        val sentences = Regex("[^.!?。！？]+[.!?。！？]?")
            .findAll(text)
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .take(max)
            .toList()
        return if (sentences.isEmpty()) text.trim() else sentences.joinToString(" ")
    }

    fun parseWordDefinition(raw: String): WordDefinitionDto {
        val root = JsonPayload.parseOutermostObject(raw)
        return WordDefinitionDto(
            word = JsonPayload.requireString(root, "word").trim(),
            english = JsonPayload.requireString(root, "english").trim(),
            exampleSpanish = JsonPayload.requireString(root, "exampleSpanish").trim(),
            exampleEnglish = JsonPayload.requireString(root, "exampleEnglish").trim()
        )
    }

    fun parseTutorReply(raw: String): TutorReplyDto {
        val root = JsonPayload.parseOutermostObject(raw)
        val replySpanish = JsonPayload.requireString(root, "replySpanish").trim()
        val sentenceCount = Regex("[.!?。！？]+").findAll(replySpanish).count().let { if (it == 0) 1 else it }
        if (sentenceCount > 2) throw MalformedAiOutputException("replySpanish must contain only 1-2 sentences")

        return TutorReplyDto(
            replySpanish = replySpanish,
            correctionSpanish = JsonPayload.optionalString(root, "correctionSpanish")?.trim()?.takeIf { it.isNotEmpty() },
            explanationShort = JsonPayload.optionalString(root, "explanationShort")?.trim()?.takeIf { it.isNotEmpty() },
            englishGloss = JsonPayload.optionalString(root, "englishGloss")?.trim()?.takeIf { it.isNotEmpty() }
        )
    }
}
