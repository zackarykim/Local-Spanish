package com.localspanish.accelerator.domain.lesson

import com.localspanish.accelerator.domain.text.KnownWordMatcher

data class SpanishWordToken(
    val text: String,
    val normalized: String
)

object SpanishTokenization {
    private val tokenRegex = Regex("[\\p{L}\\p{M}\\p{N}'_-]+")

    fun wordTokens(text: String): List<SpanishWordToken> =
        tokenRegex.findAll(text)
            .map { match -> match.value }
            .filter { it.isNotBlank() }
            .map { SpanishWordToken(text = it, normalized = KnownWordMatcher.normalizeWord(it.lowercase())) }
            .filter { it.normalized.isNotEmpty() }
            .toList()

    fun findPhraseRanges(text: String, phrase: String): List<IntRange> {
        if (phrase.isBlank()) return emptyList()
        val cleanedPhrase = phrase.trim()
        val ranges = mutableListOf<IntRange>()
        var searchFrom = 0
        while (searchFrom < text.length) {
            val found = text.indexOf(cleanedPhrase, startIndex = searchFrom, ignoreCase = true)
            if (found < 0) break
            ranges.add(found until found + cleanedPhrase.length)
            searchFrom = found + cleanedPhrase.length
        }
        return ranges
    }

    fun findTokenRange(text: String, normalizedToken: String): IntRange? {
        val match = tokenRegex.findAll(text).firstOrNull { token ->
            KnownWordMatcher.normalizeWord(token.value.lowercase()) == normalizedToken
        } ?: return null
        return match.range
    }
}
