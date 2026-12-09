package com.localspanish.accelerator.domain.ai

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import com.google.gson.Gson
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.models.ModelStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Crash-isolated native inference service. Declared `android:process=":ai"`.
 * Native SIGSEGV/SIGABRT in LiteRT-LM/Sherpa can terminate only this process.
 */
class AiService : Service() {
    private val gson = Gson()
    private var runtime: LocalAiRuntime? = null

    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        runCatching { CrashLog.init(applicationContext).record(throwable, "ai-service-coroutine") }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + coroutineExceptionHandler)
    private val dispatchMutex = Mutex() // reset/close cannot interleave with an in-flight native operation

    private val incomingMessenger = Messenger(
        Handler(Looper.getMainLooper(), Handler.Callback { message ->
            val operation = message.what
            val requestId = message.arg1
            val replyTo = message.replyTo
            try {
                receive(message)
            } catch (t: Throwable) {
                recordCrash(t, "AiService.receive")
                sendReply(replyTo, operation, requestId, failureBundle("Native AI request could not be received safely", t, true))
            }
            true
        })
    )

    override fun onCreate() {
        try {
            super.onCreate()
            runtime = createRuntime()
        } catch (t: Throwable) {
            runtime = null
            recordCrash(t, "AiService.onCreate")
        }
    }

    override fun onBind(intent: Intent): IBinder = incomingMessenger.binder

    override fun onDestroy() {
        val current = runtime
        runtime = null
        try { current?.close() } catch (t: Throwable) { recordCrash(t, "AiService.onDestroy.close") }
        try { serviceScope.cancel() } catch (t: Throwable) { recordCrash(t, "AiService.onDestroy.cancel") }
        try { super.onDestroy() } catch (t: Throwable) { recordCrash(t, "AiService.onDestroy") }
    }

    private fun receive(message: android.os.Message) {
        val operation = message.what
        val requestId = message.arg1
        val replyTo = message.replyTo

        serviceScope.launch {
            val response = try {
                val requestData = message.data ?: Bundle()
                dispatchMutex.withLock { dispatch(operation, requestData) }
            } catch (t: CancellationException) {
                failureBundle("Native AI operation $operation was cancelled", t, retryable = true)
            } catch (t: Throwable) {
                recordCrash(t, "ai-service-operation-$operation.last_operation=${readNativeOperation()}")
                failureBundle(
                    message = "Native AI operation $operation failed safely: ${t.javaClass.name}: ${t.message ?: "no message"}; last operation=${readNativeOperation()}",
                    cause = t,
                    retryable = true
                )
            }
            sendReply(replyTo, operation, requestId, response)
        }
    }

    private fun sendReply(replyTo: android.os.Messenger?, operation: Int, requestId: Int, response: Bundle) {
        if (replyTo == null) return
        try {
            val reply = android.os.Message.obtain()
            reply.what = operation
            reply.arg1 = requestId
            reply.data = response
            replyTo.send(reply)
        } catch (t: Throwable) {
            // A caller/process that died must not take down `:ai`; preserve diagnostics for other callers.
            recordCrash(t, "AiService.replyTo.send.operation=$operation.requestId=$requestId")
        }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try { CrashLog.init(applicationContext).record(throwable, tag) } catch (_: Throwable) { /* never crash on diagnostics */ }
    }

    private fun createRuntime(): LocalAiRuntime =
        LocalAiRuntime(ModelStorageManager(applicationContext), applicationContext)

    private suspend fun dispatch(operation: Int, data: Bundle): Bundle {
        if (operation == AiIpcProtocol.OP_RESET) {
            val current = runtime
            runtime = null
            try { current?.close() } catch (t: Throwable) { recordCrash(t, "AiService.OP_RESET.close") }
            runtime = createRuntime()
            return success()
        }

        if (operation == AiIpcProtocol.OP_CLOSE) {
            val current = runtime
            runtime = null
            try { current?.close() } catch (t: Throwable) { recordCrash(t, "AiService.OP_CLOSE.close") }
            return success()
        }

        val ai = runtime ?: throw LocalAiException("Native AI runtime is not initialized")

        return when (operation) {
            AiIpcProtocol.OP_INITIALIZE_LLM -> {
                ai.initializeLlm()
                success()
            }

            AiIpcProtocol.OP_GENERATE_SENTENCES -> resultBundle(
                ai.generateSentences(
                    word = readWord(data, AiIpcProtocol.KEY_WORD_JSON),
                    knownWords = readWords(data, AiIpcProtocol.KEY_KNOWN_WORDS_JSON),
                    count = data.getInt(AiIpcProtocol.KEY_COUNT, 4)
                )
            ) { gson.toJson(it) }

            AiIpcProtocol.OP_GENERATE_PODCAST_SCRIPT -> resultBundle(
                ai.generatePodcastScript(
                    focusWords = readWords(data, AiIpcProtocol.KEY_FOCUS_WORDS_JSON),
                    knownWords = readWords(data, AiIpcProtocol.KEY_KNOWN_WORDS_JSON),
                    topicHint = data.getString(AiIpcProtocol.KEY_TOPIC_HINT)
                )
            ) { gson.toJson(it) }

            AiIpcProtocol.OP_GENERATE_MICRO_RESPONSE_QUESTION -> resultBundle(
                ai.generateMicroResponseQuestion(
                    focusWords = readWords(data, AiIpcProtocol.KEY_FOCUS_WORDS_JSON),
                    knownWords = readWords(data, AiIpcProtocol.KEY_KNOWN_WORDS_JSON)
                )
            ) { gson.toJson(it) }

            AiIpcProtocol.OP_DEFINE_WORD -> resultBundle(
                ai.defineWord(
                    word = data.getString(AiIpcProtocol.KEY_WORD_TEXT).orEmpty(),
                    knownWords = readWords(data, AiIpcProtocol.KEY_KNOWN_WORDS_JSON)
                )
            ) { gson.toJson(it) }

            AiIpcProtocol.OP_GENERATE_TUTOR_REPLY -> resultBundle(
                ai.generateTutorReply(
                    userTranscriptEs = data.getString(AiIpcProtocol.KEY_USER_TRANSCRIPT).orEmpty(),
                    knownWords = readWords(data, AiIpcProtocol.KEY_KNOWN_WORDS_JSON),
                    focusWords = readWords(data, AiIpcProtocol.KEY_FOCUS_WORDS_JSON),
                    history = readTutorTurns(data.getString(AiIpcProtocol.KEY_HISTORY_JSON))
                )
            ) { gson.toJson(it) }

            AiIpcProtocol.OP_SYNTHESIZE_SPEECH -> resultBundle(
                ai.synthesizeSpeech(
                    text = data.getString(AiIpcProtocol.KEY_TEXT).orEmpty(),
                    voiceId = data.getString(AiIpcProtocol.KEY_VOICE_ID).orEmpty().ifBlank { "female" },
                    outputWavFile = java.io.File(data.getString(AiIpcProtocol.KEY_OUTPUT_WAV_FILE).orEmpty())
                )
            ) { it.absolutePath }

            AiIpcProtocol.OP_TRANSCRIBE_AUDIO_FILE -> resultBundle(
                ai.transcribeAudioFile(java.io.File(data.getString(AiIpcProtocol.KEY_WAV_FILE).orEmpty()))
            ) { it }

            AiIpcProtocol.OP_TRANSCRIBE_SAMPLES -> {
                val (samples, sampleRate) = AiIpcPayloads.readSamplesFromFile(
                    data.getString(AiIpcProtocol.KEY_SAMPLES_FILE)
                )
                val requestedRate = data.getInt(AiIpcProtocol.KEY_SAMPLE_RATE, sampleRate)
                resultBundle(ai.transcribeSamples(samples = samples, sampleRate = requestedRate)) { it }
            }

            AiIpcProtocol.OP_ACCEPT_VAD_WAVEFORM -> {
                val (samples, _) = AiIpcPayloads.readSamplesFromFile(
                    data.getString(AiIpcProtocol.KEY_SAMPLES_FILE)
                )
                when (val result = ai.acceptVadWaveform(samples)) {
                    is AiResult.Success -> {
                        val segments = result.value
                        if (segments.isEmpty()) {
                            success()
                        } else {
                            val file = AiIpcPayloads.writeSegmentsToCache(cacheDir, segments)
                            Bundle().apply {
                                putBoolean(AiIpcProtocol.KEY_OK, true)
                                putString(AiIpcProtocol.KEY_SEGMENTS_FILE, file.absolutePath)
                            }
                        }
                    }
                    is AiResult.Failure -> {
                        recordCrash(result.cause ?: LocalAiException(result.message), "AiService.AiResult.Failure")
                        failureBundle(result.message, result.cause, result.retryable)
                    }
                }
            }

            AiIpcProtocol.OP_IS_SPEECH_DETECTED -> resultBundle(ai.isSpeechDetected()) { it.toString() }
            AiIpcProtocol.OP_RESET_VAD -> resultBundle(ai.resetVad()) { null }
            AiIpcProtocol.OP_FLUSH_VAD -> when (val result = ai.flushVad()) {
                is AiResult.Success -> {
                    val segments = result.value
                    if (segments.isEmpty()) {
                        success()
                    } else {
                        val file = AiIpcPayloads.writeSegmentsToCache(cacheDir, segments)
                        Bundle().apply {
                            putBoolean(AiIpcProtocol.KEY_OK, true)
                            putString(AiIpcProtocol.KEY_SEGMENTS_FILE, file.absolutePath)
                        }
                    }
                }
                is AiResult.Failure -> {
                    recordCrash(result.cause ?: LocalAiException(result.message), "AiService.AiResult.Failure")
                    failureBundle(result.message, result.cause, result.retryable)
                }
            }
            else -> failureBundle("Unknown native AI IPC operation: $operation", retryable = false)
        }
    }

    private fun readWord(data: Bundle, key: String): WordEntity {
        val json = data.getString(key).orEmpty()
        return gson.fromJson(json, WordEntity::class.java) ?: throw LocalAiException("Missing WordEntity IPC payload `$key`")
    }

    private fun readWords(data: Bundle, key: String): List<WordEntity> {
        val json = data.getString(key).orEmpty()
        if (json.isBlank()) return emptyList()
        return gson.fromJson(json, Array<WordEntity>::class.java).orEmpty().toList()
    }

    private fun readTutorTurns(json: String?): List<TutorTurn> {
        if (json.isNullOrBlank()) return emptyList()
        return gson.fromJson(json, Array<TutorTurn>::class.java).orEmpty().toList()
    }

    private fun <T> resultBundle(result: AiResult<T>, serializer: (T) -> String?): Bundle = when (result) {
        is AiResult.Success -> success(serializer(result.value))
        is AiResult.Failure -> {
            recordCrash(result.cause ?: LocalAiException(result.message), "AiService.AiResult.Failure")
            failureBundle(result.message, result.cause, result.retryable)
        }
    }

    private fun success(value: String? = null): Bundle = Bundle().apply {
        putBoolean(AiIpcProtocol.KEY_OK, true)
        if (value != null) putString(AiIpcProtocol.KEY_VALUE, value)
    }

    private fun failureBundle(message: String, cause: Throwable? = null, retryable: Boolean = true): Bundle = Bundle().apply {
        putBoolean(AiIpcProtocol.KEY_OK, false)
        putString(AiIpcProtocol.KEY_MESSAGE, message)
        putBoolean(AiIpcProtocol.KEY_RETRYABLE, retryable)
        if (cause != null) putString(AiIpcProtocol.KEY_CAUSE, cause.javaClass.name + ": " + (cause.message ?: ""))
    }

    private fun readNativeOperation(): String = runCatching {
        val external = getExternalFilesDir("logs")
        val root = external ?: filesDir.resolve("logs")
        val file = java.io.File(root, "last_native_op.txt")
        if (file.isFile) file.readText(Charsets.UTF_8).lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "UNKNOWN" } else "UNKNOWN"
    }.getOrDefault("UNKNOWN")
}
