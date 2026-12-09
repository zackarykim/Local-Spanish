package com.localspanish.accelerator.podcasts

import android.content.Context
import com.google.gson.Gson
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.LocalAiException
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.PodcastScriptDto
import com.localspanish.accelerator.domain.ai.runAi
import com.localspanish.accelerator.domain.text.KnownWordMatcher
import java.io.File

class PodcastRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val runtime: LocalAiRuntime
) {
    private val gson = Gson()
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    suspend fun generateEpisode(
        topicHint: String? = null,
        onProgress: (String) -> Unit = {}
    ): AiResult<PodcastEpisodeEntity> = runAi {
        onProgress("1/2 Writing 10-14 line script…")
        val wordDao = database.wordDao()

        val recentlyLearned = wordDao.getRecentlyLearned(12)
        val knownFromState = wordDao.getKnownWords(260)
        val starterKnown = wordDao.getRankRange(1, 50)
        val knownWords = (knownFromState + starterKnown + recentlyLearned).distinctBy { it.id }.take(80)

        val focusWords = selectFocusWords(recentlyLearned, knownWords, knownCount = wordDao.countKnown())
        val scriptResult = runtime.generatePodcastScript(
            focusWords = focusWords,
            knownWords = knownWords,
            topicHint = topicHint
        )
        val script = when (scriptResult) {
            is AiResult.Success -> scriptResult.value
            is AiResult.Failure -> throw LocalAiException(scriptResult.message ?: "Podcast script generation failed", scriptResult.cause)
        }
        onProgress("2/2 Rendering audio (0/${script.segments.size})…")

        val audioDir = (context.getExternalFilesDir("podcasts") ?: context.filesDir.resolve("podcasts")).apply { mkdirs() }
        val outputFile = File(audioDir, "podcast_${System.currentTimeMillis()}.wav")

        val rendered = PodcastRenderer.renderTwoVoicePcm16(
            script = script,
            outputFile = outputFile,
            synthesizeSpeech = { text, voiceId, segmentOutput ->
                val synthResult = runtime.synthesizeSpeech(text, voiceId, segmentOutput)
                when (synthResult) {
                    is AiResult.Success -> synthResult.value
                    is AiResult.Failure -> throw LocalAiException(synthResult.message ?: "TTS synthesis failed", synthResult.cause)
                }
            },
            femaleVoiceId = prefs.getString(KEY_FEMALE_VOICE, "female").orEmpty().ifBlank { "female" },
            maleVoiceId = prefs.getString(KEY_MALE_VOICE, "male").orEmpty().ifBlank { "male" },
            onSegmentProgress = { current, total ->
                onProgress("2/2 Rendering audio ($current/$total)…")
            }
        )

        val spanishText = rendered.segments.joinToString(" ") { it.spanishText }
        val knownRatio = script.knownRatioPercent
            ?: KnownWordMatcher.knownRatioPercent(
                spanishText = spanishText,
                knownWords = knownWords + focusWords,
                extraKnownWords = focusWords.map { it.spanish }
            ).coerceIn(0, 100)

        val episode = PodcastEpisodeEntity(
            title = script.title.trim().ifEmpty { "Episodio local" },
            topicTag = script.topicTag.trim().ifEmpty { topicHint?.trim().orEmpty().ifBlank { "everyday" } },
            focusWordIdsJson = gson.toJson(focusWords.map { it.id }),
            knownRatioPercent = knownRatio,
            durationMs = rendered.durationMs,
            audioFilePath = rendered.audioFile.absolutePath,
            segmentsJson = gson.toJson(rendered.segments),
            createdAt = System.currentTimeMillis()
        )

        val id = database.podcastEpisodeDao().insert(episode)
        episode.copy(id = id)
    }

    suspend fun maybeAutoGenerate(force: Boolean = false, topicHint: String? = null): AiResult<PodcastEpisodeEntity?> = runAi {
        if (force) return@runAi when (val ge = generateEpisode(topicHint)) {
            is AiResult.Success -> ge.value
            is AiResult.Failure -> throw LocalAiException(ge.message ?: "Podcast generation failed", ge.cause)
        }

        val knownCount = database.wordDao().countKnown()
        if (knownCount < AUTO_GENERATE_WORDS_ADVANCED) return@runAi null

        val hasEpisodes = database.podcastEpisodeDao().countAll() > 0
        val lastKnownCount = prefs.getInt(KEY_LAST_AUTO_KNOWN_COUNT, if (hasEpisodes) knownCount - AUTO_GENERATE_WORDS_ADVANCED else 0)
        val shouldGenerate = !hasEpisodes || knownCount >= lastKnownCount + AUTO_GENERATE_WORDS_ADVANCED
        if (!shouldGenerate) return@runAi null

        val generatedResult = generateEpisode(topicHint)
        val generated = when (generatedResult) {
            is AiResult.Success -> generatedResult.value
            is AiResult.Failure -> throw LocalAiException(generatedResult.message ?: "Podcast auto-generation failed", generatedResult.cause)
        }
        prefs.edit().putInt(KEY_LAST_AUTO_KNOWN_COUNT, knownCount).apply()
        return@runAi generated
    }

    suspend fun episodes(count: Int = 50): List<PodcastEpisodeEntity> = database.podcastEpisodeDao().getRecent(count)

    fun observeEpisodes() = database.podcastEpisodeDao().observeAll()

    /**
     * Removes the episode row and its generated audio file. Returns true when a
     * row existed and was deleted.
     */
    suspend fun deleteEpisode(id: Long): Boolean {
        val episode = database.podcastEpisodeDao().getById(id) ?: return false
        database.podcastEpisodeDao().delete(id)
        deleteAudioFile(episode.audioFilePath)
        return true
    }

    private fun deleteAudioFile(path: String) {
        if (path.isBlank()) return
        try {
            val file = File(path)
            val roots = listOfNotNull(
                context.getExternalFilesDir("podcasts"),
                File(context.filesDir, "podcasts")
            ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return
            if (roots.any { root -> canonical.path.startsWith(root.path + File.separator) }) {
                canonical.delete()
            }
        } catch (_: Throwable) {
            // Audio cleanup is best-effort; the DB row is already gone.
        }
    }

    suspend fun addWordToDrills(rawWord: String): WordEntity? = WordLookupRepository(context, database, runtime).addToDrills(rawWord)

    private fun selectFocusWords(recentlyLearned: List<WordEntity>, knownWords: List<WordEntity>, knownCount: Int): List<WordEntity> {
        val primary = recentlyLearned.take(12)
        if (primary.size >= 12) return primary

        val knownFiller = knownWords
            .filterNot { known -> primary.any { it.id == known.id } }
            .take(12 - primary.size)
        val starterFiller = knownWords
            .filterNot { known -> (primary + knownFiller).any { it.id == known.id } }
            .take(12 - primary.size - knownFiller.size)

        return (primary + knownFiller + starterFiller).distinctBy { it.id }.take(12).ifEmpty {
            knownWords.take(12)
        }
    }

    companion object {
        const val AUTO_GENERATE_WORDS_ADVANCED = 10
        private const val PREFS_NAME = "podcast_generation"
        private const val KEY_LAST_AUTO_KNOWN_COUNT = "last_auto_known_count"
        private const val KEY_FEMALE_VOICE = "female_voice_id"
        private const val KEY_MALE_VOICE = "male_voice_id"
    }
}

fun decodePodcastSegments(segmentsJson: String): List<RenderedPodcastSegment> {
    if (segmentsJson.isBlank()) return emptyList()
    return try {
        val array = Gson().fromJson(segmentsJson, Array<RenderedPodcastSegment>::class.java)
        array.orEmpty().toList().sortedBy { it.startMs }
    } catch (t: Throwable) {
        try { com.localspanish.accelerator.domain.ai.CrashLog.get()?.record(t, "PodcastRepository.decodePodcastSegments") } catch (_: Throwable) { }
        emptyList()
    }
}

fun activeSegmentIndex(segments: List<RenderedPodcastSegment>, positionMs: Long): Int {
    if (segments.isEmpty()) return -1
    val active = segments.indexOfLast { it.startMs <= positionMs && positionMs < it.endMs }
    if (active >= 0) return active
    val lastEnded = segments.indexOfLast { it.endMs <= positionMs }
    return lastEnded.coerceAtLeast(0)
}
