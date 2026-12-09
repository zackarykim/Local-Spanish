package com.localspanish.accelerator.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiException
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.ModelMissingException
import com.localspanish.accelerator.domain.ai.RemoteLocalAiRuntime
import com.localspanish.accelerator.models.ModelStorageManager
import com.localspanish.accelerator.podcasts.PodcastRepository
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class PodcastAutoWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        runAutoPodcast()
    } catch (_: ModelMissingException) {
        Result.success()
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        recordCrash(t, "PodcastAutoWorker.preflight")
        retryOrFailure()
    }

    private suspend fun runAutoPodcast(): Result {
        val modelStorage = ModelStorageManager(applicationContext)
        if (!modelStorage.allModelsReady()) return Result.success() // Explicit model setup is incomplete.

        // Reuse app `:ai`, when available, instead of resetting/closing a runtime another screen owns.
        val appSharedRuntime = findSharedRuntime()
        val ownedRuntime = if (appSharedRuntime == null) RemoteLocalAiRuntime(applicationContext, modelStorage) else null
        val runtime: LocalAiRuntime = appSharedRuntime ?: ownedRuntime!!

        return try {
            val repository = PodcastRepository(applicationContext, AppDatabase.get(applicationContext), runtime)
            when (val result: AiResult<PodcastEpisodeEntity?> = repository.maybeAutoGenerate(force = false)) {
                is AiResult.Success -> Result.success()
                is AiResult.Failure -> {
                    recordCrash(LocalAiException(result.message, result.cause), "PodcastAutoWorker.maybeAutoGenerate")
                    if (result.retryable && runAttemptCount < 3) Result.retry() else Result.failure()
                }
            }
        } catch (_: ModelMissingException) {
            Result.success()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "PodcastAutoWorker.doWork")
            retryOrFailure()
        } finally {
            try { ownedRuntime?.close() } catch (t: Throwable) { recordCrash(t, "PodcastAutoWorker.close") }
        }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try { CrashLog.init(applicationContext).record(throwable, tag) } catch (_: Throwable) { /* best effort */ }
    }

    private fun retryOrFailure(): Result =
        if (runAttemptCount < 3) Result.retry() else Result.failure()

    private fun findSharedRuntime(): LocalAiRuntime? {
        val app = applicationContext.applicationContext as? com.localspanish.accelerator.SpanishAcceleratorApp ?: return null
        return try { app.container.localAiRuntime } catch (_: UninitializedPropertyAccessException) { null }
    }
}

object PodcastAutoScheduler {
    const val WORK_NAME = "podcast_auto_generate"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<PodcastAutoWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun enqueueOneShot(context: Context) {
        val request = OneTimeWorkRequestBuilder<PodcastAutoWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "${WORK_NAME}_once",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
