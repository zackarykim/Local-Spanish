package com.localspanish.accelerator.domain.lesson

import com.localspanish.accelerator.domain.text.KnownWordMatcher
import kotlin.random.Random

data class ClozeChallenge(
    val originalSpanish: String,
    val maskedSpanish: String,
    val answer: String,
    val options: List<String>,
    val answerNormalized: String,
    val blankedKind: String
) {
    fun isCorrect(input: String): Boolean = ClozeValidator.isCorrect(input, answer)
}

object ClozeValidator {
    fun isCorrect(input: String, answer: String): Boolean {
        val normalizedInput = normalizeAnswer(input)
        if (normalizedInput.isEmpty()) return false

        val acceptedAnswers = answer
            .lowercase()
            .replace("(se)", "")
            .split('/', ',', ';')
            .map { normalizeAnswer(it) }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        acceptedAnswers.add(normalizeAnswer(answer))

        return normalizedInput in acceptedAnswers
    }

    fun normalizeAnswer(value: String): String {
        val stripPunctuation = value.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'').lowercase()
        return KnownWordMatcher.normalizeWord(stripPunctuation)
    }
}

object ClozeBuilder {

    private val fallbackDistractors = listOf(
        "tener", "hacer", "poder", "aunque", "mientras", "entonces", "o sea", "por si acaso",
        "casa", "día", "tiempo", "hablar", "porque", "pero", "más", "como", "por ejemplo",
        "entonces", "sin embargo", "ahora", "hoy", "saber", "ir", "estar", "ser", "muy", "bien"
    )

    private val stopWords = setOf(
        "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "al", "a", "en",
        "y", "o", "que", "se", "me", "te", "le", "les", "lo", "mi", "tu", "su", "sus", "mi",
        "este", "esta", "ese", "esa", "no", "sí", "si", "por", "para", "con", "sin", "como",
        "más", "muy", "ya", "yo", "tú", "él", "ella", "nos", "os", "es", "son", "soy"
    )

    private val connectorWords = setOf(
        "aunque", "mientras", "entonces", "porque", "pero", "sino", "sin embargo", "además",
        "o sea", "por si acaso", "por ejemplo", "tal vez", "por supuesto", "así que", "por tanto",
        "aun así", "no obstante", "mientras que", "cuando", "hasta", "hasta que", "si", "como"
    )

    fun create(
        spanishText: String,
        targetWordSpanish: String,
        candidatePool: List<String> = emptyList(),
        seed: Int = spanishText.hashCode()
    ): ClozeChallenge {
        val original = spanishText.trim()
        val maskedTarget = findMaskRange(original, targetWordSpanish)

        val range = maskedTarget?.range
            ?: findConnectorRange(original)
            ?: findContentRange(original)

        if (range == null || range.first < 0 || range.last < range.first || range.last >= original.length) {
            val firstToken = SpanishTokenization.tokenRegexLikeFirst(original)
                ?: return ClozeChallenge(original, original, "", listOf(""), "", "none")
            val tokenRange = SpanishTokenization.findTokenRange(original, firstToken.normalized) ?: (0 until firstToken.text.length)
            return buildWithRange(original, tokenRange, firstToken.text, candidatePool + targetWordSpanish, seed, "word")
        }

        val removedText = original.substring(range)
        val kind = when {
            connectorWords.any { it.equals(removedText.trim(), ignoreCase = true) } -> "connector"
            targetWordSpanish.isNotBlank() && removedText.equals(targetWordSpanish.trim(), ignoreCase = true) -> "target"
            else -> "word"
        }
        return buildWithRange(original, range, removedText, candidatePool + targetWordSpanish, seed, kind)
    }

    private data class MaskedTarget(val range: IntRange)

    private fun findMaskRange(original: String, targetWordSpanish: String): MaskedTarget? {
        val targetPhrases = targetWordSpanish
            .trim()
            .lowercase()
            .replace("(se)", "")
            .split('/', ',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(targetWordSpanish.trim()).filter { it.isNotEmpty() } }

        for (phrase in targetPhrases) {
            SpanishTokenization.findPhraseRanges(original, phrase).firstOrNull()?.let { return MaskedTarget(it) }
        }

        // `ir(se)` targets inflected going forms.
        val targetKey = targetWordSpanish.lowercase().trim().replace("(se)", "")
        if (targetKey == "ir") {
            val irForms = setOf("ir", "voy", "vas", "va", "vamos", "vais", "van", "vaya", "vayas", "vayan")
            SpanishTokenization.wordTokens(original).forEach { token ->
                if (token.normalized in irForms) {
                    SpanishTokenization.findTokenRange(original, token.normalized)?.let { return MaskedTarget(it) }
                }
            }
        }

        // `el / la`, `él / ella`, etc.
        if (targetWordSpanish.contains('/')) return null
        return null
    }

    private fun findConnectorRange(original: String): IntRange? {
        val lower = original.lowercase()
        val phrase = connectorWords
            .filter { it.contains(' ') }
            .sortedByDescending { it.length }
            .firstOrNull { lower.contains(it) }
        if (phrase != null) return SpanishTokenization.findPhraseRanges(original, phrase).firstOrNull()

        val token = SpanishTokenization.wordTokens(original).firstOrNull { it.normalized in connectorWords }
            ?: return null
        return SpanishTokenization.findTokenRange(original, token.normalized)
    }

    private fun findContentRange(original: String): IntRange? {
        val token = SpanishTokenization.wordTokens(original).firstOrNull { word ->
            word.text.length >= 3 && word.normalized !in stopWords
        } ?: SpanishTokenization.wordTokens(original).firstOrNull() ?: return null
        return SpanishTokenization.findTokenRange(original, token.normalized)
    }

    private fun buildWithRange(
        original: String,
        range: IntRange,
        removedText: String,
        candidatePool: List<String>,
        seed: Int,
        kind: String
    ): ClozeChallenge {
        val inclusiveEnd = range.last + 1
        val masked = original.substring(0, range.first) + "____" + original.substring(inclusiveEnd)
        val answer = removedText.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':')
        val answerKey = ClozeValidator.normalizeAnswer(answer)

        val candidates = (candidatePool + fallbackDistractors)
            .flatMap { poolItem ->
                poolItem
                    .replace("(se)", "")
                    .split('/', ',', ';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            .filter { it.isNotBlank() }
            .filterNot { ClozeValidator.normalizeAnswer(it) == answerKey }
            .distinctBy { ClozeValidator.normalizeAnswer(it) }

        val distractors = candidates.shuffled(Random(seed)).take(2)
        val padding = listOf("porque", "casa", "hoy", "hablar").filterNot { ClozeValidator.normalizeAnswer(it) == answerKey }
        val twoDistractors = (distractors + padding).distinctBy { ClozeValidator.normalizeAnswer(it) }.take(2)
        val options = (listOf(answer.ifEmpty { removedText }) + twoDistractors)
            .filter { it.isNotBlank() }
            .distinctBy { ClozeValidator.normalizeAnswer(it) }
            .shuffled(Random(seed xor 0x5EED))

        return ClozeChallenge(
            originalSpanish = original,
            maskedSpanish = masked,
            answer = answer.ifEmpty { removedText },
            options = options.take(3).ifEmpty { listOf(answer, "porque", "casa").filter { it.isNotBlank() } },
            answerNormalized = answerKey,
            blankedKind = kind
        )
    }
}

private fun SpanishTokenization.tokenRegexLikeFirst(text: String): SpanishWordToken? =
    wordTokens(text).firstOrNull()
