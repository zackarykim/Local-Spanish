package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.WordDefinitionDto
import com.localspanish.accelerator.domain.lesson.SpanishTokenization
import com.localspanish.accelerator.domain.text.KnownWordMatcher
import java.util.Locale

object MistakeDrillExtractor {

    private val stopWords = setOf(
        "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "al", "a", "en",
        "y", "o", "que", "se", "me", "te", "le", "les", "lo", "mi", "tu", "su", "sus", "mis",
        "este", "esta", "ese", "esa", "no", "si", "sí", "por", "para", "con", "sin", "como",
        "más", "muy", "ya", "yo", "tú", "él", "ella", "nos", "os",
        "sobre", "hasta", "desde", "entre", "pero", "porque", "cuando", "donde", "dónde", "cuándo",
        "cómo", "qué", "cuál", "quién"
    )

    fun extractKeyWords(mistake: MistakeLogEntity, maxWords: Int = 4): List<String> {
        val corrected = mistake.correctedSpanishText.ifBlank { mistake.userSpokenText }.trim()
        if (corrected.isEmpty()) return emptyList()

        val explanation = mistake.explanationShort
        val original = mistake.userSpokenText

        // First recover key phrases/chunks quoted in explanation or correction text.
        val quoted = Regex("[“\"'`]([^“”\"'`]{2,80})[”\"'`]")
            .findAll(explanation + " " + corrected)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }

        val lexiconPhrases = listOf(
            "por si acaso", "o sea", "por ejemplo", "tal vez", "por supuesto", "aunque", "mientras",
            "entonces", "porque", "pero", "sin embargo", "además", "así que", "por tanto", "aun así",
            "no obstante", "mientras que", "por favor", "gracias", "de nada", "este año", "cada día",
            "por la tarde", "por la mañana", "por la noche", "de nada"
        ).filter { corrected.contains(it, ignoreCase = true) || original.contains(it, ignoreCase = true) }

        val tokenCandidates = SpanishTokenization.wordTokens(corrected)
            .map { it.text.trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'') }
            .filter { token ->
                val normalized = KnownWordMatcher.normalizeWord(token.lowercase(Locale.ROOT))
                token.length >= 3 && normalized !in stopWords && token.lowercase(Locale.ROOT) !in stopWords
            }

        return (quoted.toList() + lexiconPhrases + tokenCandidates)
            .map { it.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'') }
            .filter { it.isNotBlank() }
            .distinctBy { KnownWordMatcher.normalizeWord(it.lowercase(Locale.ROOT)) }
            .take(maxWords)
    }
}

class MistakeReviewRepository(
    private val database: AppDatabase,
    private val runtime: LocalAiRuntime
) {

    suspend fun markResolved(id: Long) = database.mistakeLogDao().markResolved(id)
    suspend fun markUnresolved(id: Long) = database.mistakeLogDao().markUnresolved(id)
    suspend fun recent(count: Int = 50): List<MistakeLogEntity> = database.mistakeLogDao().getRecent(count)

    suspend fun practiceInDrills(mistake: MistakeLogEntity): List<WordEntity> {
        val corrected = mistake.correctedSpanishText.ifBlank { mistake.userSpokenText }
        val original = mistake.userSpokenText
        val wordDao = database.wordDao()
        val allWords = wordDao.getAll()

        // Prefer real lexicon entries already named/matched inside the correction.
        val existingMatches = allWords
            .filter { word ->
                KnownWordMatcher.containsTarget(corrected, word) ||
                    KnownWordMatcher.containsTarget(original, word) ||
                    corrected.contains(word.spanish, ignoreCase = true)
            }
            .sortedByDescending { it.spanish.length }
            .take(4)

        val keys = MistakeDrillExtractor.extractKeyWords(mistake)
        val addedOrUpdated = mutableListOf<WordEntity>()

        // Add matched existing words back to FSRS.
        for (word in existingMatches) {
            val updated = word.copy(dueAtEpochMs = 0L)
            wordDao.update(updated)
            addedOrUpdated.add(updated)
        }

        if (addedOrUpdated.isEmpty()) {
            val knownWords = (wordDao.getRankRange(1, 50) + wordDao.getKnownWords(80)).distinctBy { it.id }
            for (key in keys) {
                val match = findWordMatch(allWords + addedOrUpdated, key)
                if (match != null) {
                    val updated = match.copy(dueAtEpochMs = 0L)
                    wordDao.update(updated)
                    addedOrUpdated.add(updated)
                    continue
                }

                val definitionResult = runtime.defineWord(key, knownWords)
                val definition = when (definitionResult) {
                    is AiResult.Success -> definitionResult.value
                    is AiResult.Failure -> WordDefinitionDto(key, key, key, key)
                }
                val spanish = key
                val english = definition.english.trim().ifEmpty { key }
                val nextRank = ((wordDao.getAll().maxOfOrNull { it.rank } ?: 0) + addedOrUpdated.size + 1)
                    .coerceAtLeast(1)
                val created = WordEntity(
                    rank = nextRank,
                    spanish = spanish,
                    english = english,
                    pos = if (key.contains(' ')) "chunk" else "word",
                    fsrsState = FsrsState.NEW,
                    dueAtEpochMs = 0L
                )
                val id = wordDao.insert(created)
                if (id > 0L) addedOrUpdated.add(created.copy(id = id))
            }
        }

        return addedOrUpdated.distinctBy { it.id }.take(4)
    }

    private fun findWordMatch(words: List<WordEntity>, key: String): WordEntity? {
        val normalizedKey = KnownWordMatcher.normalizeWord(key.lowercase(Locale.ROOT).trim())
        return words.firstOrNull { it.spanish.equals(key, ignoreCase = true) }
            ?: words.firstOrNull { KnownWordMatcher.normalizeWord(it.spanish.lowercase(Locale.ROOT)) == normalizedKey }
            ?: words.firstOrNull { KnownWordMatcher.containsTarget(key, it) }
    }
}
