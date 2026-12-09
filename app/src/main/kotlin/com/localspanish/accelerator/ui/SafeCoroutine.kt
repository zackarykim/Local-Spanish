package com.localspanish.accelerator.ui

import android.content.Context
import com.localspanish.accelerator.domain.ai.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler

/** Shared non-fatal coroutine policy for all app ViewModels. */
fun safeCoroutineExceptionHandler(
    context: Context?,
    tag: String,
    onError: (String) -> Unit = {}
): CoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    if (throwable is CancellationException) return@CoroutineExceptionHandler
    val message = throwable.message?.ifBlank { null } ?: throwable::class.java.simpleName
    runCatching { onError("$message. Retry; diagnostics saved.") }
    context?.applicationContext?.let { appContext ->
        runCatching { CrashLog.init(appContext).record(throwable, tag) }
    }
}

fun coroutineErrorMessage(throwable: Throwable): String =
    throwable.message?.ifBlank { null } ?: throwable::class.java.simpleName
