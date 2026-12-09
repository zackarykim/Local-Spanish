package com.localspanish.accelerator.ui.setup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.models.ModelDownloadManager
import com.localspanish.accelerator.ui.safeCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Safe coroutine boundary for Settings model scanning, downloads, permissions, and diagnostics. */
class ModelSetupViewModel(
    private val appContext: Context,
    val downloadManager: ModelDownloadManager
) : ViewModel() {
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    val coroutineExceptionHandler: CoroutineExceptionHandler = safeCoroutineExceptionHandler(
        context = appContext,
        tag = "ModelSetupViewModel"
    ) { message -> _errorMessage.value = message }

    fun launch(block: suspend () -> Unit): Job = viewModelScope.launch(coroutineExceptionHandler) { block() }

    fun checkLocalModels() = launch { downloadManager.checkLocalModels() }
    fun startDownloadMissing() = downloadManager.startDownloadMissing()
    fun reportError(throwable: Throwable) {
        _errorMessage.value = throwable.message?.ifBlank { null } ?: throwable::class.java.simpleName
        runCatching { CrashLog.init(appContext).record(throwable, "ModelSetupViewModel") }
    }

    fun clearError() { _errorMessage.value = null }
}
