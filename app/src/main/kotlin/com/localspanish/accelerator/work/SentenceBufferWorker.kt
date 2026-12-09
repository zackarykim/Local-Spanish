package com.localspanish.accelerator.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.SentenceCardEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiException
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.ModelMissingException
import com.localspanish.accelerator.domain.ai.RemoteLocalAiRuntime
import com.localspanish.accelerator.domain.text.KnownWordMatcher
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.TimeUnit

class SentenceBufferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        runSentenceBuffer()
    } catch (_: ModelMissingException) {
        Result.success()
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        recordCrash(t, "SentenceBufferWorker.preflight")
        retryOrFailure()
    }

    private suspend fun runSentenceBuffer(): Result {
        val database = AppDatabase.get(applicationContext)
        val sentenceDao = database.sentenceCardDao()
        val wordDao = database.wordDao()

        val readyTarget = READY_TARGET
        val alreadyReady = sentenceDao.countUnusedReadyWithAudio()
        if (alreadyReady >= readyTarget) return Result.success()

        val modelStorage = com.localspanish.accelerator.models.ModelStorageManager(applicationContext)
        if (!modelStorage.allModelsReady()) return Result.success() // First-run model setup is incomplete.

        val wordsToGenerate = wordDao.getNextLearnable(count = 3)
            .ifEmpty { wordDao.getDueReviews(System.currentTimeMillis(), count = 3) }
            .ifEmpty { wordDao.getRankRange(1, 12).take(3) }
        if (wordsToGenerate.isEmpty()) return Result.success()

        val knownWords = (wordDao.getKnownWords(64) + wordDao.getRankRange(1, 32).take(32)).distinctBy { it.id }
        val appSharedRuntime = findSharedRuntime()
        val ownedRuntime = if (appSharedRuntime == null) RemoteLocalAiRuntime(applicationContext, modelStorage) else null
        val runtime: LocalAiRuntime = appSharedRuntime ?: ownedRuntime!!
        val promptKnownWords = knownWords.take(48)
        val audioDir = (applicationContext.getExternalFilesDir("audio") ?: applicationContext.filesDir.resolve("audio"))
            .apply { mkdirs() }

        return try {
            runtime.initializeLlm()
            val inserted = mutableListOf<SentenceCardEntity>()
            for (word in wordsToGenerate) {
                val needed = (readyTarget - sentenceDao.countUnusedReadyWithAudio()).coerceIn(1, 4)
                val generatedResult = runtime.generateSentences(word, promptKnownWords + word, count = needed)
                val generated = when (generatedResult) {
                    is AiResult.Success -> generatedResult.value
                    is AiResult.Failure -> {
                        recordCrash(
                            LocalAiException(generatedResult.message, generatedResult.cause),
                            "SentenceBufferWorker.generateSentences.${word.id}"
                        )
                        emptyList()
                    }
                }
                val existingSentences = sentenceDao.getForWord(word.id).map { it.spanishText.trim().lowercase() }.toSet()
                val fresh = generated.filterNot { it.spanish.trim().lowercase() in existingSentences }

                for (sentence in fresh) {
                    val safeName = "sentence_${word.id}_${System.currentTimeMillis()}_${inserted.size}.wav"
                    val outputFile = File(audioDir, safeName)
                    val audioPath = when (val synthResult = runtime.synthesizeSpeech(sentence.spanish, voiceId = "female", outputWavFile = outputFile)) {
                        is AiResult.Success -> synthResult.value.absolutePath
                        is AiResult.Failure -> {
                            // Blank audio is still renderable on demand; keep the valid sentence + diagnostics.
                            recordCrash(LocalAiException(synthResult.message, synthResult.cause), "SentenceBufferWorker.synthesizeSpeech")
                            if (outputFile.exists() && outputFile.length() == 0L) outputFile.delete()
                            ""
                        }
                    }

                    val knownRatio = KnownWordMatcher.knownRatioPercent(
                        spanishText = sentence.spanish,
                        knownWords = knownWords + word,
                        extraKnownWords = listOf(word.spanish)
                    )
                    val verifiedRatio = sentence.knownRatioPercent ?: knownRatio
                    inserted.add(
                        SentenceCardEntity(
                            targetWordId = word.id,
                            spanishText = sentence.spanish.trim(),
                            englishText = sentence.english.trim(),
                            grammarNote = sentence.grammarNote.trim(),
                            audioWavPath = audioPath,
                            difficultyTier = difficultyTier(verifiedRatio, knownRatio),
                            isUsed = false
                        )
                    )
                    if (sentenceDao.countUnusedReadyWithAudio() + inserted.size >= readyTarget) break
                }
            }

            if (inserted.isNotEmpty()) sentenceDao.insertAll(inserted)
            Result.success()
        } catch (_: ModelMissingException) {
            Result.success()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "SentenceBufferWorker.doWork")
            retryOrFailure()
        } finally {
            try { ownedRuntime?.close() } catch (t: Throwable) { recordCrash(t, "SentenceBufferWorker.close") }
        }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try {
            CrashLog.init(applicationContext).record(throwable, tag)
        } catch (_: Throwable) {
            // Best-effort diagnostics must never replace the original worker failure.
        }
    }

    private fun retryOrFailure(): Result =
        if (runAttemptCount < 3) Result.retry() else Result.failure()

    private fun findSharedRuntime(): LocalAiRuntime? {
        val app = applicationContext.applicationContext as? com.localspanish.accelerator.SpanishAcceleratorApp ?: return null
        return try { app.container.localAiRuntime } catch (_: UninitializedPropertyAccessException) { null }
    }

    private fun difficultyTier(reportedKnownRatio: Int, locallyEstimatedKnownRatio: Int): Int {
        val ratio = (reportedKnownRatio + locallyEstimatedKnownRatio) / 2
        return when {
            ratio >= 90 -> 1
            ratio >= 85 -> 2
            else -> 3
        }
    }

    companion object {
        const val READY_TARGET = 24
        const val WORK_NAME = "sentence_audio_buffer"
    }
}

object SentenceBufferScheduler {
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<SentenceBufferWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            SentenceBufferWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun enqueueOneShot(context: Context) {
        val request = androidx.work.OneTimeWorkRequestBuilder<SentenceBufferWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "${SentenceBufferWorker.WORK_NAME}_once",
            androidx.work.ExistingWorkPolicy.REPLACE,
            request
        )
    }
}

fun wordsForIplusOne(word: WordEntity, knownWords: List<WordEntity>): List<WordEntity> =
    (knownWords + word).distinctBy { it.id }
