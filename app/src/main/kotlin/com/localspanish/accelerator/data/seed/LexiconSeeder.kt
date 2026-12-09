package com.localspanish.accelerator.data.seed

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.localspanish.accelerator.R
import com.localspanish.accelerator.data.db.SentenceCardEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.data.db.AppDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SeedSentence(
    @SerializedName("es") val es: String,
    @SerializedName("en") val en: String
)

data class SeedWord(
    val rank: Int,
    val spanish: String,
    val english: String,
    val pos: String,
    @SerializedName("starter_sentences") val starterSentences: List<SeedSentence> = emptyList()
)

data class SeedLexicon(
    val version: Int,
    val words: List<SeedWord>
)

object LexiconSeeder {
    private val mutex = Mutex()
    private val gson = Gson()

    suspend fun seedIfEmpty(context: Context, database: AppDatabase): Boolean = mutex.withLock {
        val wordDao = database.wordDao()
        val sentenceDao = database.sentenceCardDao()
        val wordsAlreadyPresent = wordDao.countAll() > 0

        val rawJson = context.resources.openRawResource(R.raw.spanish_top_1000)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val seed = parse(rawJson)
        require(seed.version == 1) { "Unsupported lexicon version ${seed.version}" }
        require(seed.words.size == 1000) { "Expected 1,000 seed words, got ${seed.words.size}" }
        require(seed.words.map { it.rank } == (1..1000).toList()) { "Seed ranks must be contiguous 1..1000" }
        require(seed.words.take(50).all { it.starterSentences.isNotEmpty() }) {
            "Starter sentences are required for ranks #1-#50"
        }

        val wordEntities = seed.words.sortedBy { it.rank }.map { word ->
            WordEntity(
                rank = word.rank,
                spanish = word.spanish.trim(),
                english = word.english.trim(),
                pos = word.pos.trim().ifEmpty { "word" }
            )
        }
        // INSERT OR IGNORE both seeds a fresh database and repairs a partial
        // word seed without duplicating an existing lexicon.
        wordDao.insertAll(wordEntities)

        val idsByRank = wordDao.getAll().associate { it.rank to it.id }
        var insertedStarterCards = false

        // Guarantee real matching SentenceCardEntity rows for ranks #1-#50.
        // `audioWavPath` deliberately starts EMPTY; audio is synthesized on
        // demand and lesson loading never depends on generated WAV files.
        for (word in seed.words.sortedBy { it.rank }.take(50)) {
            val targetWordId = idsByRank[word.rank] ?: continue
            val existingSentences = sentenceDao.getForWord(targetWordId)
            for (sentence in word.starterSentences) {
                if (sentence.es.isBlank() || sentence.en.isBlank()) continue
                val spanishText = sentence.es.trim()
                val englishText = sentence.en.trim()
                val alreadyPresent = existingSentences.any { existing ->
                    existing.spanishText.trim().equals(spanishText, ignoreCase = true) &&
                        existing.englishText.trim().equals(englishText, ignoreCase = true)
                }
                if (alreadyPresent) continue

                sentenceDao.insert(
                    SentenceCardEntity(
                        targetWordId = targetWordId,
                        spanishText = spanishText,
                        englishText = englishText,
                        grammarNote = "",
                        audioWavPath = "",
                        difficultyTier = 1,
                        isUsed = false
                    )
                )
                insertedStarterCards = true
            }
        }

        insertedStarterCards || !wordsAlreadyPresent
    }

    fun parse(rawJson: String): SeedLexicon {
        val parsed = gson.fromJson(rawJson, SeedLexicon::class.java)
            ?: throw IllegalArgumentException("Empty lexicon JSON")
        return parsed.copy(words = parsed.words.orEmpty())
    }
}
