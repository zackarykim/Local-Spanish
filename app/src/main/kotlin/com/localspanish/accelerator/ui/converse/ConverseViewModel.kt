package com.localspanish.accelerator.ui.converse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.data.repository.DailyMetricsRepository
import com.localspanish.accelerator.data.repository.MistakeLogRepository
import com.localspanish.accelerator.speech.ConverseCallSummary
import com.localspanish.accelerator.speech.ConverseScenario
import com.localspanish.accelerator.speech.ConverseSessionController
import com.localspanish.accelerator.ui.safeCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import java.io.File

class ConverseViewModel(app: SpanishAcceleratorApp) : ViewModel() {
    private val db = app.container.database
    private val runtime = app.container.localAiRuntime
    private val context = app.applicationContext

    val coroutineExceptionHandler: CoroutineExceptionHandler = safeCoroutineExceptionHandler(
        context = context,
        tag = "ConverseViewModel",
        onError = ::reportError
    )

    private val controller = ConverseSessionController(
        runtime = runtime,
        scope = viewModelScope + coroutineExceptionHandler,
        knownWordsProvider = {
            (db.wordDao().getKnownWords(240) + db.wordDao().getRankRange(1, 50)).distinctBy { it.id }
        },
        focusWordsProvider = {
            db.wordDao().getRecentlyLearned(12).ifEmpty { db.wordDao().getRankRange(1, 12) }
        },
        mistakeLogRepository = MistakeLogRepository(db.mistakeLogDao()),
        mistakeLogDao = db.mistakeLogDao(),
        dailyMetricsRepository = DailyMetricsRepository(db.dailyMetricsDao()),
        tempDir = context.cacheDir.resolve("converse_tts").apply { mkdirs() }.let { File(it, "session") },
        appContext = context.applicationContext
    )

    val state = controller.state

    fun start() = controller.start()
    fun pause() = controller.pause()
    fun resume() = controller.resume()
    fun toggleMuted() = controller.toggleMuted()
    fun toggleSubtitles() = controller.toggleSubtitles()
    fun replayLastReply() = controller.replayLastReply()
    fun onTapToInterruptOrSend() = controller.onTapToInterruptOrSend()
    fun sendCurrentTurn() = controller.sendCurrentTurn()
    fun sendTextTurn(text: String) = controller.sendTextTurn(text)
    fun setScenario(scenario: ConverseScenario) = controller.setScenario(scenario)
    suspend fun endCall(): ConverseCallSummary = controller.endCall()
    fun close() = controller.close()

    fun launch(block: suspend () -> Unit): Job = viewModelScope.launch(coroutineExceptionHandler) { block() }
    fun reportError(message: String) { controller.reportError(message) }
    val errorMessage: String? get() = controller.state.value.error

    override fun onCleared() {
        controller.close()
    }
}

class ConverseViewModelFactory(private val app: SpanishAcceleratorApp) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ConverseViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ConverseViewModel(app) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class ${modelClass.name}")
    }
}
