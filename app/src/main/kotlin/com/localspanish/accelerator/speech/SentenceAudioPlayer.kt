package com.localspanish.accelerator.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Plays Spanish sentence audio. Blank/missing rendered audio is synthesized on
 * demand; Android system Spanish TTS is the final fallback. Synthesis or
 * playback errors are reported instead of leaving a silent no-op.
 */
class SentenceAudioPlayer(
    private val appContext: Context? = null,
    private val synthesizeSpeech: (suspend (spokenText: String, outputWavFile: File) -> Boolean)? = null
) : AutoCloseable {
    private var mediaPlayer: MediaPlayer? = null
    private var activeCompletion: (() -> Unit)? = null
    private var pendingJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler: Handler? = try { Looper.getMainLooper()?.let { Handler(it) } } catch (_: Throwable) { null }

    fun play(
        filePath: String,
        speed: Float = 1.0f,
        onCompletion: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
        spokenText: String? = null
    ) {
        if (dispatchOnMainIfNeeded { play(filePath, speed, onCompletion, onError, spokenText) }) return
        stop()

        val file = if (filePath.isBlank()) null else runCatching { File(filePath) }.getOrNull()
        if (file != null && runCatching { file.isFile && file.length() > 0L }.getOrDefault(false)) {
            playExistingFile(file.absolutePath, speed, onCompletion, onError, spokenText)
            return
        }

        if (spokenText.isNullOrBlank()) {
            reportError(onError, if (filePath.isBlank()) "No audio or Spanish text available" else "Audio file missing: $filePath", "SentenceAudioPlayer.missingWithoutText")
            return
        }

        val job = scope.launch {
            val outputFile = fallbackOutputFile()
            val primaryRendered = try {
                synthesizeSpeech?.invoke(spokenText, outputFile) == true
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recordCrash(t, "SentenceAudioPlayer.primaryRender")
                false
            }

            if (primaryRendered && outputFile.isFile && outputFile.length() > 0L) {
                playExistingFile(outputFile.absolutePath, speed, onCompletion, onError, spokenText)
                return@launch
            }

            if (outputFile.exists()) outputFile.delete()

            val context = appContext
            if (context != null) {
                val systemRendered = try {
                    synthesizeWithAndroidSystemTts(context, spokenText, outputFile)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    recordCrash(t, "SentenceAudioPlayer.androidRender")
                    false
                }
                if (systemRendered && outputFile.isFile && outputFile.length() > 0L) {
                    playExistingFile(outputFile.absolutePath, speed, onCompletion, onError, spokenText)
                    return@launch
                }
                if (outputFile.exists()) outputFile.delete()
            }

            reportError(onError, "Spanish audio could not be rendered; rendered audio, local TTS, and Android TTS all failed", "SentenceAudioPlayer.allRenderingFailed")
        }
        pendingJob = job
    }

    private fun fallbackOutputFile(): File {
        val cacheRoot = appContext?.cacheDir?.resolve("sentence_audio_fallback")?.apply { mkdirs() }
            ?: File(System.getProperty("java.io.tmpdir"), "sentence_audio_fallback").apply { mkdirs() }
        return File(cacheRoot, "sentence_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.wav")
    }

    private fun playExistingFile(
        filePath: String,
        speed: Float = 1.0f,
        onCompletion: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
        spokenText: String? = null
    ) {
        val file = runCatching { File(filePath) }.getOrNull()
        if (file == null || !runCatching { file.isFile && file.length() > 0L }.getOrDefault(false)) {
            reportError(onError, "Audio file missing: $filePath", "SentenceAudioPlayer.playExistingFile.missing")
            return
        }

        // Pause any podcast audio that might be competing for output.
        AudioFocusCoordinator.pausePodcasts()

        try {
            val player = MediaPlayer()
            // Use consistent audio attributes for speech playback across the app.
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            activeCompletion = onCompletion
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { completed ->
                try { completed.release() } catch (_: Throwable) { }
                if (mediaPlayer === completed) mediaPlayer = null
                val completion = activeCompletion
                activeCompletion = null
                invokeCompletion(completion, "SentenceAudioPlayer.onCompletion")
            }
            player.setOnErrorListener { failedPlayer, _, _ ->
                try { failedPlayer.release() } catch (_: Throwable) { }
                if (mediaPlayer === failedPlayer) mediaPlayer = null
                val completion = activeCompletion
                activeCompletion = null
                reportError(onError, "MediaPlayer failed for ${file.name}", "SentenceAudioPlayer.MediaPlayer.onError")
                invokeCompletion(completion, "SentenceAudioPlayer.onErrorCompletion")
                true
            }
            player.prepare()
            val clampedSpeed = speed.coerceIn(0.5f, 2.0f)
            try {
                player.playbackParams = player.playbackParams.setSpeed(clampedSpeed)
            } catch (_: Throwable) {
                // Play at native speed rather than rejecting otherwise playable audio.
            }
            player.start()
            mediaPlayer = player
        } catch (t: Throwable) {
            reportError(onError, t.message ?: t::class.java.simpleName, "SentenceAudioPlayer.playExistingFile", t)
            stop()
            // `spokenText` reserved for callers; rendered-audio failure has
            // already exercised local + Android fallbacks before this point.
        }
    }

    fun stop() {
        if (dispatchOnMainIfNeeded { stop() }) return
        pendingJob?.cancel()
        pendingJob = null

        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            try { player.stop() } catch (_: Throwable) { }
            try { player.reset() } catch (_: Throwable) { }
            try { player.release() } catch (_: Throwable) { }
        }
        val completion = activeCompletion
        activeCompletion = null
        invokeCompletion(completion, "SentenceAudioPlayer.stop")
    }

    override fun close() = stop()

    private fun dispatchOnMainIfNeeded(action: () -> Unit): Boolean {
        val looper = try { Looper.getMainLooper() } catch (_: Throwable) { null } ?: return false
        if (Looper.myLooper() == looper) return false
        val handler = mainHandler ?: return false
        return try { handler.post(action) } catch (t: Throwable) { recordCrash(t, "SentenceAudioPlayer.dispatchMain"); false }
    }

    private fun invokeCompletion(completion: (() -> Unit)?, tag: String) {
        if (completion == null) return
        try { completion.invoke() } catch (t: Throwable) { recordCrash(t, "$tag.callback") }
    }

    private fun reportError(onError: ((String) -> Unit)?, message: String, tag: String, cause: Throwable? = null) {
        val clean = message.ifBlank { "Spanish audio playback failed" }
        recordCrash(cause ?: LocalAiException(clean), tag)
        if (onError == null) return
        try { onError.invoke(clean) } catch (t: Throwable) { recordCrash(t, "$tag.callback") }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try {
            val log = appContext?.let { CrashLog.init(it.applicationContext) } ?: CrashLog.get()
            log?.record(throwable, tag)
        } catch (_: Throwable) { /* audio diagnostics must never create a crash */ }
    }
}
