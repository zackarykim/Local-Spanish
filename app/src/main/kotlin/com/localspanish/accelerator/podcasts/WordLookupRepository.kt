package com.localspanish.accelerator.podcasts

import android.content.Context
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.WordDefinitionDto
import com.localspanish.accelerator.domain.lesson.SpanishTokenization
import com.localspanish.accelerator.domain.text.KnownWordMatcher
import java.util.Locale

data class WordLookup(
    val requestedWord: String,
    val spanish: String,
    val english: String,
    val frequencyRank: Int?,
    val exampleSpanish: String,
    val exampleEnglish: String,
    val alreadyInLexicon: Boolean
)

class WordLookupRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val runtime: LocalAiRuntime
) {
    suspend fun lookup(rawWord: String): WordLookup {
        val requested = rawWord.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'')
        if (requested.isEmpty()) return WordLookup(rawWord, rawWord, "", null, "", "", false)

        val knownWords = database.wordDao().getKnownWords(240) + database.wordDao().getRankRange(1, 50)
        val match = findWordMatch(requested)

        if (match != null) {
            val example = findExampleForMatch(match, requested)
            return WordLookup(
                requestedWord = requested,
                spanish = match.spanish,
                english = match.english,
                frequencyRank = match.rank,
                exampleSpanish = example?.first.orEmpty(),
                exampleEnglish = example?.second.orEmpty(),
                alreadyInLexicon = true
            )
        }

        val aiDefinitionResult = runtime.defineWord(requested, knownWords.distinctBy { it.id })
        val aiDefinition = when (aiDefinitionResult) {
            is AiResult.Success -> aiDefinitionResult.value
            is AiResult.Failure -> WordDefinitionDto(requested, requested, requested, requested)
        }
        return WordLookup(
            requestedWord = requested,
            spanish = requested,
            english = aiDefinition.english,
            frequencyRank = null,
            exampleSpanish = aiDefinition.exampleSpanish,
            exampleEnglish = aiDefinition.exampleEnglish,
            alreadyInLexicon = false
        )
    }

    suspend fun addToDrills(rawWord: String): WordEntity? {
        val requested = rawWord.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'')
        if (requested.isEmpty()) return null

        val match = findWordMatch(requested)
        if (match != null) {
            val updated = match.copy(
                dueAtEpochMs = 0L,
                fsrsState = if (match.fsrsState == FsrsState.NEW) FsrsState.NEW else match.fsrsState
            )
            database.wordDao().update(updated)
            return updated
        }

        val definitionResult = runtime.defineWord(requested, database.wordDao().getRankRange(1, 50))
        val definition = when (definitionResult) {
            is AiResult.Success -> definitionResult.value
            is AiResult.Failure -> WordDefinitionDto(requested, requested, requested, requested)
        }
        val allWords = database.wordDao().getAll()
        val nextRank = (allWords.maxOfOrNull { it.rank } ?: 0) + 1
        val created = WordEntity(
            rank = nextRank,
            spanish = requested,
            english = definition.english.trim().ifEmpty { requested },
            pos = "word",
            fsrsState = FsrsState.NEW,
            dueAtEpochMs = 0L
        )
        val id = database.wordDao().insert(created)
        if (id <= 0L) return null
        return created.copy(id = id)
    }

    private suspend fun findWordMatch(requested: String): WordEntity? {
        val exact = database.wordDao().getBySpanish(requested)
        if (exact != null) return exact

        val normalizedRequested = KnownWordMatcher.normalizeWord(requested.lowercase(Locale.ROOT).trim())
        val all = database.wordDao().getAll()

        return all.firstOrNull { word -> word.spanish.equals(requested, ignoreCase = true) }
            ?: all.firstOrNull { word ->
                KnownWordMatcher.normalizeWord(word.spanish.lowercase(Locale.ROOT)) == normalizedRequested
            }
            ?: all.firstOrNull { word ->
                word.spanish
                    .replace("(se)", "")
                    .split('/', ',', ';')
                    .map { it.trim().lowercase(Locale.ROOT) }
                    .any { variant -> KnownWordMatcher.normalizeWord(variant) == normalizedRequested }
            }
    }

    private suspend fun findExampleForMatch(match: WordEntity, requestedWord: String): Pair<String, String>? {
        val sentence = database.sentenceCardDao().getForWord(match.id).firstOrNull { it.spanishText.isNotBlank() }
        if (sentence != null) return sentence.spanishText to sentence.englishText

        val recentlyUsed = database.sentenceCardDao().getRecent(80).firstOrNull { card ->
            card.targetWordId == match.id || KnownWordMatcher.containsTarget(card.spanishText, match) ||
                SpanishTokenization.wordTokens(card.spanishText).any { it.normalized == KnownWordMatcher.normalizeWord(requestedWord.lowercase()) }
        }
        if (recentlyUsed != null) return recentlyUsed.spanishText to recentlyUsed.englishText

        // No local sentence yet: ask only the local LLM, never cloud.
        val generatedResult = runtime.defineWord(match.spanish, listOf(match) + database.wordDao().getRankRange(1, 50))
        val generated = when (generatedResult) {
            is AiResult.Success -> generatedResult.value
            is AiResult.Failure -> WordDefinitionDto(match.spanish, match.spanish, match.spanish, match.spanish)
        }
        return generated.exampleSpanish to generated.exampleEnglish
    }
}
