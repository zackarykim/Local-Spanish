package com.localspanish.accelerator.domain.ai

/**
 * Sealed result type for every local AI inference call.
 *
 * ViewModels consume this and render a clean retryable error banner instead of
 * letting a native JNI / LiteRT-LM / Sherpa-ONNX exception force-close the app.
 */
sealed class AiResult<out T> {
    data class Success<T>(val value: T) : AiResult<T>()
    data class Failure(
        val message: String,
        val cause: Throwable? = null,
        val retryable: Boolean = true
    ) : AiResult<Nothing>()
}

/**
 * Runs a suspend block and converts any exception into [AiResult.Failure] so
 * ViewModels can show a clean retryable error banner instead of force-closing.
 */
suspend fun <T> runAi(block: suspend () -> T): AiResult<T> =
    try {
        AiResult.Success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        // Cancellation is control flow, never a user-facing native-AI failure.
        throw e
    } catch (e: Throwable) {
        AiResult.Failure(e.message ?: e.toString(), e, retryable = true)
    }
