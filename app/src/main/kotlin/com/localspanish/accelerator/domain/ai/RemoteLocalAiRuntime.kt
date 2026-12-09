package com.localspanish.accelerator.domain.ai

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.TransactionTooLargeException
import com.google.gson.Gson
import com.localspanish.accelerator.data.db.WordEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Main-process, crash-isolated [LocalAiRuntime].
 *
 * Every LiteRT-LM / Sherpa-ONNX JNI call lives in `AiService` on process
 * `:ai`. Native `SIGSEGV` / `SIGABRT` kills only that child process; pending
 * calls are completed as [AiResult.Failure], pending UI remains intact, and
 * `onServiceDisconnected` / `DeadObjectException` are converted to errors.
 */
class RemoteLocalAiRuntime(
    context: Context,
    private val modelStorageManager: com.localspanish.accelerator.models.ModelStorageManager
) : LocalAiRuntime(modelStorageManager, context.applicationContext) {

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()
    private val requestIds = AtomicInteger(0)
    private val remoteClosed = AtomicBoolean(false)

    @Volatile private var service: Messenger? = null
    @Volatile private var bound = false
    @Volatile private var connected = false
    @Volatile private var connectionReady = CompletableDeferred<Unit>()

    private val replyMessenger = Messenger(
        Handler(Looper.getMainLooper(), Handler.Callback { message ->
            val id = message.arg1
            try {
                val response = message.data ?: Bundle()
                pending.remove(id)?.complete(response)
            } catch (t: Throwable) {
                // Malformed/unreadable IPC must complete this request, not kill the main process.
                recordCrash(t, "remote-ai-reply.message.data.requestId=$id")
                pending.remove(id)?.complete(errorBundle("Could not read native AI response safely"))
            }
            true
        })
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = Messenger(binder)
            connected = true
            connectionReady.complete(Unit)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            connected = false
            connectionReady = CompletableDeferred()
            val lastOperation = readNativeOperation()
            if (lastOperation == "TTS_INIT") {
                // Sherpa aborted inside native construction. Persist a safe
                // bypass; rebind + retry uses Android TTS, never OfflineTts.
                try { modelStorageManager.setBypassNativeSherpaTts(true) } catch (t: Throwable) { recordCrash(t, "remote-ai-onServiceDisconnected.bypassTts") }
            }
            val message = nativeCrashMessage("onServiceDisconnected")
            recordCrash(LocalAiException(message), "remote-ai-onServiceDisconnected.last_operation=$lastOperation.component=${name.flattenToShortString()}")
            failPending(message)
        }

        override fun onBindingDied(name: ComponentName) {
            service = null
            connected = false
            val message = nativeCrashMessage("onBindingDied")
            recordCrash(LocalAiException(message), "remote-ai-onBindingDied.last_operation=${readNativeOperation()}.component=${name.flattenToShortString()}")
            failPending(message)
            try { appContext.unbindService(this) } catch (t: Throwable) { recordCrash(t, "remote-ai-onBindingDied.unbind") }
            bound = false
            connectionReady = CompletableDeferred()
        }

        override fun onNullBinding(name: ComponentName) {
            service = null
            connected = false
            val message = "Native AI service returned a null binding; operation failed safely. Last operation=${readNativeOperation()}. Retry available. Check Diagnostics & Crash Log + last_native_op.txt."
            recordCrash(LocalAiException(message), "remote-ai-onNullBinding.component=${name.flattenToShortString()}")
            failPending(message)
            connectionReady.complete(Unit) // wake waiter; it rechecks `connected` and returns false quickly
        }
    }

    override suspend fun initializeLlm(): Unit {
        val response = rawRequest(AiIpcProtocol.OP_INITIALIZE_LLM)
        if (!response.getBoolean(AiIpcProtocol.KEY_OK)) {
            throw LocalAiException(response.getString(AiIpcProtocol.KEY_MESSAGE) ?: "Remote LLM initialization failed")
        }
    }

    override suspend fun generateSentences(
        word: WordEntity,
        knownWords: List<WordEntity>,
        count: Int
    ): AiResult<List<GeneratedSentenceDto>> {
        val data = Bundle().apply {
            putString(AiIpcProtocol.KEY_WORD_JSON, gson.toJson(word))
            putString(
                AiIpcProtocol.KEY_KNOWN_WORDS_JSON,
                AiIpcPayloads.capWordsJson(knownWords, AiIpcProtocol.MAX_KNOWN_WORDS)
            )
            putInt(AiIpcProtocol.KEY_COUNT, count)
        }
        return request(AiIpcProtocol.OP_GENERATE_SENTENCES, data) { response ->
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), Array<GeneratedSentenceDto>::class.java).orEmpty().toList()
        }
    }

    override suspend fun generatePodcastScript(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>,
        topicHint: String?
    ): AiResult<PodcastScriptDto> {
        val data = Bundle().apply {
            putString(
                AiIpcProtocol.KEY_FOCUS_WORDS_JSON,
                AiIpcPayloads.capWordsJson(focusWords, AiIpcProtocol.MAX_FOCUS_WORDS)
            )
            putString(
                AiIpcProtocol.KEY_KNOWN_WORDS_JSON,
                AiIpcPayloads.capWordsJson(knownWords, AiIpcProtocol.MAX_KNOWN_WORDS)
            )
            putString(AiIpcProtocol.KEY_TOPIC_HINT, AiIpcPayloads.capText(topicHint, AiIpcProtocol.MAX_TOPIC_CHARS))
        }
        return request(AiIpcProtocol.OP_GENERATE_PODCAST_SCRIPT, data) { response ->
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), PodcastScriptDto::class.java)
                ?: throw LocalAiException("Empty podcast script response from native AI process")
        }
    }

    override suspend fun generateMicroResponseQuestion(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>
    ): AiResult<MicroResponseQuestionDto> {
        val data = Bundle().apply {
            putString(
                AiIpcProtocol.KEY_FOCUS_WORDS_JSON,
                AiIpcPayloads.capWordsJson(focusWords, AiIpcProtocol.MAX_FOCUS_WORDS)
            )
            putString(
                AiIpcProtocol.KEY_KNOWN_WORDS_JSON,
                AiIpcPayloads.capWordsJson(knownWords, AiIpcProtocol.MAX_KNOWN_WORDS)
            )
        }
        return request(AiIpcProtocol.OP_GENERATE_MICRO_RESPONSE_QUESTION, data) { response ->
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), MicroResponseQuestionDto::class.java)
                ?: throw LocalAiException("Empty micro-response from native AI process")
        }
    }

    override suspend fun defineWord(word: String, knownWords: List<WordEntity>): AiResult<WordDefinitionDto> {
        val data = Bundle().apply {
            putString(AiIpcProtocol.KEY_WORD_TEXT, AiIpcPayloads.capText(word, 120))
            putString(
                AiIpcProtocol.KEY_KNOWN_WORDS_JSON,
                AiIpcPayloads.capWordsJson(knownWords, AiIpcProtocol.MAX_KNOWN_WORDS)
            )
        }
        return request(AiIpcProtocol.OP_DEFINE_WORD, data) { response ->
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), WordDefinitionDto::class.java)
                ?: throw LocalAiException("Empty word definition from native AI process")
        }
    }

    override suspend fun generateTutorReply(
        userTranscriptEs: String,
        knownWords: List<WordEntity>,
        focusWords: List<WordEntity>,
        history: List<TutorTurn>
    ): AiResult<TutorReplyDto> {
        val cappedHistory = AiIpcPayloads.capHistory(history, AiIpcProtocol.MAX_HISTORY_TURNS)
        val data = Bundle().apply {
            putString(AiIpcProtocol.KEY_USER_TRANSCRIPT, AiIpcPayloads.capText(userTranscriptEs, AiIpcProtocol.MAX_TRANSCRIPT_CHARS))
            putString(
                AiIpcProtocol.KEY_KNOWN_WORDS_JSON,
                AiIpcPayloads.capWordsJson(knownWords, AiIpcProtocol.MAX_KNOWN_WORDS)
            )
            putString(
                AiIpcProtocol.KEY_FOCUS_WORDS_JSON,
                AiIpcPayloads.capWordsJson(focusWords, AiIpcProtocol.MAX_FOCUS_WORDS)
            )
            putString(AiIpcProtocol.KEY_HISTORY_JSON, AiIpcPayloads.toJson(cappedHistory))
        }
        return request(AiIpcProtocol.OP_GENERATE_TUTOR_REPLY, data) { response ->
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), TutorReplyDto::class.java)
                ?: throw LocalAiException("Empty tutor reply from native AI process")
        }
    }

    override suspend fun synthesizeSpeech(
        text: String,
        voiceId: String,
        outputWavFile: File
    ): AiResult<File> {
        val data = Bundle().apply {
            putString(AiIpcProtocol.KEY_TEXT, AiIpcPayloads.capText(text, 1200))
            putString(AiIpcProtocol.KEY_VOICE_ID, AiIpcPayloads.capText(voiceId, 64).ifBlank { "female" })
            putString(AiIpcProtocol.KEY_OUTPUT_WAV_FILE, outputWavFile.absolutePath)
        }
        val remoteResult = request(AiIpcProtocol.OP_SYNTHESIZE_SPEECH, data) { response ->
            File(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty().ifBlank { outputWavFile.absolutePath })
        }
        if (remoteResult is AiResult.Success) return remoteResult

        // If `:ai` died before its own Sherpa + Android fallback could render,
        // synthesize directly from this still-alive main process.
        if (text.isNotBlank()) {
            outputWavFile.parentFile?.mkdirs()
            if (outputWavFile.exists()) outputWavFile.delete()
            val rendered = com.localspanish.accelerator.speech.synthesizeWithAndroidSystemTts(
                context = appContext,
                text = AiIpcPayloads.capText(text, 1200),
                outputWavFile = outputWavFile
            )
            if (rendered && outputWavFile.isFile && outputWavFile.length() > 0L) return AiResult.Success(outputWavFile)
            if (outputWavFile.exists()) outputWavFile.delete()
        }
        return remoteResult
    }

    override suspend fun transcribeAudioFile(wavFile: File): AiResult<String> {
        val data = Bundle().apply { putString(AiIpcProtocol.KEY_WAV_FILE, wavFile.absolutePath) }
        return request(AiIpcProtocol.OP_TRANSCRIBE_AUDIO_FILE, data) { it.getString(AiIpcProtocol.KEY_VALUE).orEmpty() }
    }

    override suspend fun transcribeSamples(samples: FloatArray, sampleRate: Int): AiResult<String> {
        val cacheDir = appContext.cacheDir
        val samplesFile = try {
            AiIpcPayloads.writeSamplesToCache(cacheDir, samples, sampleRate)
        } catch (t: Throwable) {
            return AiResult.Failure("Could not prepare audio for speech recognition: ${t.message}", t, retryable = true)
        }
        val data = Bundle().apply {
            putString(AiIpcProtocol.KEY_SAMPLES_FILE, samplesFile.absolutePath)
            putInt(AiIpcProtocol.KEY_SAMPLE_RATE, sampleRate)
        }
        val result = request(AiIpcProtocol.OP_TRANSCRIBE_SAMPLES, data) { it.getString(AiIpcProtocol.KEY_VALUE).orEmpty() }
        AiIpcPayloads.deleteFileQuietly(samplesFile.absolutePath)
        return result
    }

    override suspend fun acceptVadWaveform(samples: FloatArray): AiResult<List<FloatArray>> {
        val cacheDir = appContext.cacheDir
        val samplesFile = try {
            AiIpcPayloads.writeSamplesToCache(cacheDir, samples, 16000)
        } catch (t: Throwable) {
            return AiResult.Failure("Could not prepare audio for speech detection: ${t.message}", t, retryable = true)
        }
        val data = Bundle().apply { putString(AiIpcProtocol.KEY_SAMPLES_FILE, samplesFile.absolutePath) }
        val result = request(AiIpcProtocol.OP_ACCEPT_VAD_WAVEFORM, data) { response ->
            val segmentsFile = response.getString(AiIpcProtocol.KEY_SEGMENTS_FILE)
            if (!segmentsFile.isNullOrBlank()) {
                AiIpcPayloads.readSegmentsFromFile(segmentsFile)
            } else {
                // Back-compat for tiny/legacy responses.
                gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), Array<FloatArray>::class.java).orEmpty().toList()
            }
        }
        AiIpcPayloads.deleteFileQuietly(samplesFile.absolutePath)
        return result
    }

    override suspend fun isSpeechDetected(): AiResult<Boolean> =
        request(AiIpcProtocol.OP_IS_SPEECH_DETECTED) { it.getString(AiIpcProtocol.KEY_VALUE)?.toBooleanStrictOrNull() == true }

    override suspend fun resetVad(): AiResult<Unit> = request(AiIpcProtocol.OP_RESET_VAD) { Unit }

    override suspend fun flushVad(): AiResult<List<FloatArray>> = request(AiIpcProtocol.OP_FLUSH_VAD) { response ->
        val segmentsFile = response.getString(AiIpcProtocol.KEY_SEGMENTS_FILE)
        if (!segmentsFile.isNullOrBlank()) {
            AiIpcPayloads.readSegmentsFromFile(segmentsFile)
        } else {
            gson.fromJson(response.getString(AiIpcProtocol.KEY_VALUE).orEmpty(), Array<FloatArray>::class.java).orEmpty().toList()
        }
    }

    /** Close native resources in `:ai`, recreate it cleanly, and leave the bound service available. */
    suspend fun resetNativeRuntime() {
        val first = rawRequest(AiIpcProtocol.OP_RESET)
        if (first.getBoolean(AiIpcProtocol.KEY_OK)) return

        recordCrash(LocalAiException(first.getString(AiIpcProtocol.KEY_MESSAGE).orEmpty().ifBlank { "Native reset failed" }), "remote-ai-reset.retry")
        rebind()
        val retry = rawRequestOnce(AiIpcProtocol.OP_RESET)
        if (!retry.getBoolean(AiIpcProtocol.KEY_OK)) {
            throw LocalAiException(retry.getString(AiIpcProtocol.KEY_MESSAGE).orEmpty().ifBlank { "Native reset failed safely; retry available" })
        }
    }

    private suspend fun <T> request(
        operation: Int,
        data: Bundle = Bundle(),
        extractValue: (Bundle) -> T
    ): AiResult<T> {
        val response = rawRequest(operation, data)
        if (!response.getBoolean(AiIpcProtocol.KEY_OK)) {
            return AiResult.Failure(
                message = response.getString(AiIpcProtocol.KEY_MESSAGE) ?: "Native AI process operation failed",
                cause = response.getString(AiIpcProtocol.KEY_CAUSE)?.let { LocalAiException(it) },
                retryable = response.getBoolean(AiIpcProtocol.KEY_RETRYABLE, true)
            )
        }
        return try {
            AiResult.Success(extractValue(response))
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "remote-ai-decode.operation=$operation")
            AiResult.Failure(
                message = "Could not decode native AI response for operation $operation: ${t.message}",
                cause = t,
                retryable = true
            )
        }
    }

    private suspend fun rawRequest(operation: Int, data: Bundle = Bundle()): Bundle {
        val firstAttempt = rawRequestOnce(operation, data)
        val retryOnceOperation = operation == AiIpcProtocol.OP_GENERATE_PODCAST_SCRIPT ||
            operation == AiIpcProtocol.OP_GENERATE_TUTOR_REPLY ||
            operation == AiIpcProtocol.OP_SYNTHESIZE_SPEECH
        if (retryOnceOperation && !firstAttempt.getBoolean(AiIpcProtocol.KEY_OK)) {
            rebind()
            return rawRequestOnce(operation, Bundle(data))
        }
        return firstAttempt
    }

    /** Retry policy: a disconnected/failed native operation gets one clean rebind + retry. */
    private fun rebind() {
        if (bound) {
            try {
                appContext.unbindService(connection)
            } catch (t: IllegalArgumentException) {
                // Already unbound / service not registered; safe to ignore.
            } catch (t: Throwable) {
                recordCrash(t, "remote-ai-rebind.unbind")
            }
        }
        bound = false
        connected = false
        service = null
        connectionReady = CompletableDeferred()
    }

    private suspend fun rawRequestOnce(operation: Int, data: Bundle = Bundle()): Bundle {
        if (remoteClosed.get()) return errorBundle("Remote AI runtime is closed")

        if (!ensureBound()) {
            return errorBundle("Could not bind native AI process. Check model diagnostics; operation failed safely.")
        }

        val id = requestIds.incrementAndGet()
        val deferred = CompletableDeferred<Bundle>()
        pending[id] = deferred

        try {
            // Guard: never send an oversized Binder transaction.
            AiIpcPayloads.assertBundleSmall(data, operation)

            val request = android.os.Message.obtain()
            request.what = operation
            request.arg1 = id
            request.data = data
            request.replyTo = replyMessenger
            val messenger = service
            if (messenger == null) {
                pending.remove(id)
                return errorBundle("Native AI process disconnected before request; last operation=${readNativeOperation()}")
            }
            messenger.send(request)
            return deferred.await()
        } catch (t: CancellationException) {
            pending.remove(id)
            throw t
        } catch (t: Throwable) {
            pending.remove(id)
            // Never crash the app/process on oversized IPC; return a clean actionable failure.
            if (AiIpcPayloads.isTransactionTooLarge(t)) {
                val size = runCatching { AiIpcPayloads.bundleDataSizeBytes(data) }.getOrDefault(-1)
                recordCrash(
                    LocalAiException("TransactionTooLargeException on op=$operation size=${size}B", t),
                    "remote-ai-ipc.too-large"
                )
                return Bundle().apply {
                    putBoolean(AiIpcProtocol.KEY_OK, false)
                    putString(
                        AiIpcProtocol.KEY_MESSAGE,
                        "Audio or prompt payload exceeded IPC limit; try a shorter phrase."
                    )
                    putBoolean(AiIpcProtocol.KEY_RETRYABLE, true)
                    putString(AiIpcProtocol.KEY_CAUSE, "TransactionTooLargeException:${t.message.orEmpty()}")
                }
            }
            recordCrash(t, "remote-ai-ipc")
            return errorBundle(nativeCrashMessage(t::class.java.simpleName + ": " + (t.message ?: "")))
        }
    }

    private suspend fun ensureBound(): Boolean {
        if (connected) return true
        if (remoteClosed.get()) return false

        if (!bound) {
            val intent = Intent(appContext, AiService::class.java)
            val backoffsMs = longArrayOf(0L, 150L, 400L, 800L)
            var boundOk = false
            for ((index, delayMs) in backoffsMs.withIndex()) {
                if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
                val ready = CompletableDeferred<Unit>()
                connectionReady = ready
                boundOk = try {
                    appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                } catch (t: Throwable) {
                    recordCrash(t, "remote-ai-bindService.attempt=$index")
                    false
                }
                if (boundOk) {
                    bound = true
                    break
                }
                // bindService returned false (service starting/recovering); retry with backoff.
                recordCrash(
                    LocalAiException("bindService returned false (attempt ${index + 1}/${backoffsMs.size})"),
                    "remote-ai-bindService.false"
                )
            }
            if (!boundOk) {
                bound = false
                connected = false
                return false
            }
        }

        if (connected) return true
        val ready = connectionReady
        val connectedNow = withTimeoutOrNull(15_000L) {
            runCatching { ready.await() }
            connected
        } == true
        if (!connectedNow) {
            // Leave state recoverable; next call will retry bind.
            recordCrash(LocalAiException("Timed out waiting for :ai onServiceConnected"), "remote-ai-bind-timeout")
        }
        return connectedNow
    }

    private fun failPending(message: String) {
        val response = errorBundle(message)
        val ids = pending.keys.toList()
        for (id in ids) {
            pending.remove(id)?.complete(response)
        }
    }

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putBoolean(AiIpcProtocol.KEY_OK, false)
        putString(AiIpcProtocol.KEY_MESSAGE, message)
        putBoolean(AiIpcProtocol.KEY_RETRYABLE, true)
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try { CrashLog.init(appContext).record(throwable, tag) } catch (_: Throwable) { /* diagnostics cannot kill session */ }
    }

    private fun nativeCrashMessage(reason: String): String {
        val operation = readNativeOperation()
        return "Native AI process crashed/disconnected during $operation. Main app preserved; operation failed safely. Retry available. Reason=$reason. Check Diagnostics & Crash Log + last_native_op.txt."
    }

    private fun readNativeOperation(): String = runCatching {
        val external = appContext.getExternalFilesDir("logs")
        val root = external ?: appContext.filesDir.resolve("logs")
        val file = File(root, "last_native_op.txt")
        if (file.isFile) file.readText(Charsets.UTF_8).lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "UNKNOWN" } else "UNKNOWN"
    }.getOrDefault("UNKNOWN")

    override fun close() {
        if (!remoteClosed.compareAndSet(false, true)) return
        failPending("Native AI runtime closed")
        val messenger = service
        if (messenger != null) {
            try {
                val message = android.os.Message.obtain()
                message.what = AiIpcProtocol.OP_CLOSE
                message.replyTo = replyMessenger
                messenger.send(message)
            } catch (t: Throwable) { recordCrash(t, "remote-ai-close.send") }
        }
        if (bound) {
            try { appContext.unbindService(connection) } catch (t: Throwable) { recordCrash(t, "remote-ai-close.unbind") }
        }
        bound = false
        connected = false
        service = null
    }
}
