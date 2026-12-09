package com.localspanish.accelerator.domain.text

import com.localspanish.accelerator.data.db.WordEntity
import java.text.Normalizer
import java.util.Locale

object KnownWordMatcher {

    private val tokenSplitRegex = Regex("[^\\p{L}\\p{M}\\p{N}'_-]+")
    private val combiningMarkRegex = Regex("\\p{Mn}+")

    fun normalizeWord(word: String): String {
        val trimmed = word.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return ""

        // Fold accents but preserve Spanish ñ. NFD turns ñ into n + combining tilde;
        // splitting around ñ before normalization keeps it separate from plain n.
        return if (trimmed.contains('ñ')) {
            trimmed.split('ñ').joinToString("ñ") { part -> foldPart(part) }
        } else {
            foldPart(trimmed)
        }
    }

    private fun foldPart(part: String): String {
        return combiningMarkRegex.replace(Normalizer.normalize(part, Normalizer.Form.NFD), "")
    }

    fun tokenizeSpanish(text: String): List<String> {
        return text
            .replace('¿', ' ')
            .replace('¡', ' ')
            .split(tokenSplitRegex)
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .map { normalizeWord(it) }
            .filter { it.isNotEmpty() }
    }

    fun knownTokenSet(knownWords: List<WordEntity>, extraKnownWords: List<String> = emptyList()): Set<String> {
        val known = mutableSetOf<String>()
        for (word in knownWords) {
            val source = word.spanish.trim().lowercase(Locale.ROOT)
            if (source.isEmpty()) continue

            // `el / la`, `él / ella`, `ir(se)`, `por si acaso`, `o sea`, etc.
            val variants = source
                .replace("(se)", "")
                .split('/', ',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            for (variant in variants) {
                known.add(normalizeWord(variant))
                tokenizeSpanish(variant).forEach { known.add(it) }
            }
        }
        for (word in extraKnownWords) {
            if (word.isBlank()) continue
            known.add(normalizeWord(word.lowercase(Locale.ROOT)))
            tokenizeSpanish(word).forEach { known.add(it) }
        }
        return known.filter { it.isNotEmpty() }.toSet()
    }

    fun knownRatioPercent(
        spanishText: String,
        knownWords: List<WordEntity>,
        extraKnownWords: List<String> = emptyList()
    ): Int {
        val tokens = tokenizeSpanish(spanishText)
        if (tokens.isEmpty()) return 0
        val known = knownTokenSet(knownWords, extraKnownWords)
        val knownCount = tokens.count { token -> token in known }
        return ((knownCount.toDouble() / tokens.size.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    private val IR_INFLECTED_FORMS = setOf(
        "ir", "voy", "vas", "va", "vamos", "vais", "van",
        "fui", "fuiste", "fue", "fuimos", "fueron", "iba", "ibas", "ibamos", "iban",
        "vaya", "vayas", "vayan", "vayamos", "vamos", "vete", "vete", "id"
    )

    private val SER_INFLECTED_FORMS = setOf(
        "ser", "soy", "eres", "es", "somos", "sois", "son",
        "fui", "fuiste", "fue", "fuimos", "fueron", "era", "eras", "eramos", "eran",
        "sea", "seas", "sean", "seamos"
    )

    fun containsTarget(spanishText: String, target: WordEntity): Boolean {
        val targetTokens = knownTokenSet(listOf(target))
        val tokens = tokenizeSpanish(spanishText).toSet()
        if (targetTokens.any { it in tokens }) return true

        val targetKey = target.spanish.lowercase(Locale.ROOT).trim()
        if (targetKey == "ir" || targetKey == "ir(se)") return tokens.any { it in IR_INFLECTED_FORMS }
        if (targetKey == "ser") return tokens.any { it in SER_INFLECTED_FORMS }

        val targetPhrases = target.spanish.lowercase(Locale.ROOT)
            .replace("(se)", "")
            .split('/', ',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val normalizedSentence = normalizeWord(spanishText.lowercase(Locale.ROOT))
        return targetPhrases.any { phrase ->
            val normalizedPhrase = normalizeWord(phrase.lowercase(Locale.ROOT))
            normalizedPhrase.length > 1 && normalizedSentence.contains(normalizedPhrase)
        }
    }
}

fun spanishSentenceCount(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    val terminalSentences = Regex("[.!?。！？]+").findAll(trimmed).count()
    return maxOf(1, terminalSentences)
}
