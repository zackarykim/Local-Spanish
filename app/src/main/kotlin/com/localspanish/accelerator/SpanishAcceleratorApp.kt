package com.localspanish.accelerator

import android.app.Application
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.repository.DailyMetricsRepository
import com.localspanish.accelerator.data.repository.MistakeLogRepository
import com.localspanish.accelerator.data.seed.LexiconSeeder
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.RemoteLocalAiRuntime
import com.localspanish.accelerator.models.ModelDownloadManager
import com.localspanish.accelerator.models.ModelStorageManager
import com.localspanish.accelerator.work.PodcastAutoScheduler
import com.localspanish.accelerator.work.SentenceBufferScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SpanishAcceleratorApp : Application() {
    lateinit var container: AppContainer
        private set

    /**
     * Global coroutine exception handler: records every coroutine crash to
     * external files dir/logs/last_crash.txt so the cause is visible without ADB.
     */
    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        CrashLog.init(applicationContext).record(throwable, "coroutine")
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + coroutineExceptionHandler)

    override fun onCreate() {
        super.onCreate()

        // Record uncaught (non-coroutine) crashes to disk before delegating.
        CrashLog.init(applicationContext).install()

        val processName = runCatching { getProcessName() }.getOrDefault("").orEmpty()
        if (processName.endsWith(":ai")) {
            // Application is created in every Android process. Native AI runs
            // only inside AiService; do not schedule work or create another
            // runtime in the crash-isolated child process.
            return
        }

        container = AppContainer(this)
        appScope.launch {
            LexiconSeeder.seedIfEmpty(applicationContext, container.database)
        }
        SentenceBufferScheduler.schedule(applicationContext)
        PodcastAutoScheduler.schedule(applicationContext)
    }
}

class AppContainer(context: android.content.Context) {
    val appContext = context.applicationContext
    val database: AppDatabase = AppDatabase.get(appContext)
    val modelStorageManager: ModelStorageManager = ModelStorageManager(appContext)
    val modelDownloadManager: ModelDownloadManager = ModelDownloadManager(
        context.applicationContext,
        modelStorageManager,
        warmUpRuntime = { localAiRuntime.initializeLlm() },
        resetAiRuntime = { (localAiRuntime as? RemoteLocalAiRuntime)?.resetNativeRuntime() }
    )
    val localAiRuntime: LocalAiRuntime = RemoteLocalAiRuntime(appContext, modelStorageManager)
    val mistakeLogRepository: MistakeLogRepository = MistakeLogRepository(database.mistakeLogDao())
    val dailyMetricsRepository: DailyMetricsRepository = DailyMetricsRepository(database.dailyMetricsDao())
}
