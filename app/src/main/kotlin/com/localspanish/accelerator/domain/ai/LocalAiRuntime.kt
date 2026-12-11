package com.localspanish.accelerator.domain.ai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.audio.WavFileWriter
import com.localspanish.accelerator.models.AsrModel
import com.localspanish.accelerator.models.AsrModelType
import com.localspanish.accelerator.models.ModelStorageManager
import com.localspanish.accelerator.speech.RealTimeMicTranscriber
import com.localspanish.accelerator.speech.SpanishVoicePreferences
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

open class LocalAiRuntime(
    private val modelStorageManager: ModelStorageManager,
    private val appContext: android.content.Context? = null
) : AutoCloseable {

    /**
     * Single-owner dispatcher: every LiteRT-LM Engine / Conversation operation is serialized
     * onto one background thread. Sherpa-ONNX TTS/ASR/VAD work is funneled through it too.
     */
    private val aiDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val closed = AtomicBoolean(false)
    private val llmMutex = Mutex()
    private val speechMutex = Mutex()

    private var safeEngine: SafeEngine? = null
    private var safeTts: SafeTts? = null
    private var activeTtsIsKokoro: Boolean = false
    private var safeAsr: SafeAsrRecognizer? = null
    private var activeAsrModel: AsrModel? = null
    private var consecutiveEmptyAsrDecodes: Int = 0
    private var safeVad: SafeVad? = null

    open suspend fun initializeLlm(): Unit = withContext(aiDispatcher) {
        ensureOpen()
        llmMutex.withLock {
            ensureLlmOnOwner()
        }
    }

    // ┌─────────────────────────────────────────────────────────────────────┐
    // │ Public AI entry points — every one returns AiResult so ViewModels   │
    // │ can show a clean retryable error banner instead of force-closing.   │
    // └─────────────────────────────────────────────────────────────────────┘

    open suspend fun generateSentences(
        word: WordEntity,
        knownWords: List<WordEntity>,
        count: Int = 4
    ): AiResult<List<GeneratedSentenceDto>> = withContext(aiDispatcher) {
        ensureOpen()
        val requestedCount = count.coerceIn(1, 12)
        val prompt = LlmPrompts.sentenceGeneration(word = word, knownWords = knownWords + word, count = requestedCount)
        val validator = { raw: String ->
            val parsed = LlmOutputParser.parseSentences(raw)
            if (parsed.size != requestedCount) {
                throw MalformedAiOutputException(
                    "Expected exactly $requestedCount sentences, got ${parsed.size}"
                )
            }
            parsed.take(requestedCount)
        }
        runAi {
            generateJsonWithRetry(
                prompt = prompt,
                schemaInstructions = SENTENCE_SCHEMA_REMINDER,
                maxOutputToken = (requestedCount * 96).coerceIn(240, 512),
                validator = validator
            )
        }
    }

    open suspend fun generatePodcastScript(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>,
        topicHint: String?
    ): AiResult<PodcastScriptDto> = withContext(aiDispatcher) {
        ensureOpen()
        val prompt = LlmPrompts.podcastScript(
            focusWords = focusWords,
            knownWords = knownWords + focusWords,
            topicHint = topicHint
        )
        val generated = runAi {
            generateJsonWithRetry(
                prompt = prompt,
                schemaInstructions = (
                    if (topicHint.isNullOrBlank()) "" else "The story must be about: ${topicHint.trim().take(120)}. "
                    ) + PODCAST_SCHEMA_REMINDER,
                // Podcast scripts are long-form; never reuse the short tutor cap.
                maxOutputToken = 1536,
                validator = { raw ->
                    val parsed = LlmOutputParser.parsePodcastScript(raw)
                    // Small on-device models often return 4-5 turns. Four is
                    // enough for a complete mini-dialogue, so accept it.
                    if (parsed.segments.size < MIN_PODCAST_SEGMENTS) {
                        throw MalformedAiOutputException(
                            "Podcast script returned only ${parsed.segments.size} dialogue turns; at least $MIN_PODCAST_SEGMENTS are required"
                        )
                    }
                    // The user asked for a topic: reject a random story so the
                    // retry gets another chance to follow it.
                    if (!topicHint.isNullOrBlank() && !mentionsTopic(parsed, topicHint)) {
                        throw MalformedAiOutputException("Podcast story ignored the requested topic: ${topicHint.take(80)}")
                    }
                    parsed
                }
            )
        }
        when {
            generated is AiResult.Success && generated.value.segments.size >= MIN_PODCAST_SEGMENTS -> generated
            // Never fail episode generation on a short/malformed script from a
            // small model: build a clean dialogue from the learner's words.
            else -> AiResult.Success(fallbackPodcastScript(focusWords, knownWords, topicHint))
        }
    }

    /** True when the story text mentions at least one significant topic word. */
    private fun mentionsTopic(script: PodcastScriptDto, topic: String): Boolean {
        val haystack = buildString {
            append(script.title).append(' ')
            append(script.topicTag).append(' ')
            script.segments.forEach {
                append(it.spanishText).append(' ')
                append(it.englishText).append(' ')
            }
        }.let(::foldForMatch)
        val tokens = foldForMatch(topic)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 }
        if (tokens.isEmpty()) return true
        return tokens.any { haystack.contains(it) }
    }

    private fun foldForMatch(value: String): String = value.lowercase()
        .replace('á', 'a').replace('é', 'e').replace('í', 'i')
        .replace('ó', 'o').replace('ú', 'u').replace('ü', 'u')
        .replace('ñ', 'n')

    /**
     * Deterministic story dialogue used when the LLM returns a script with too
     * few turns (or fails). It is a coherent market story with a small problem,
     * a reaction, and a warm resolution, so episodes stay listenable.
     */
    private fun fallbackPodcastScript(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>,
        topicHint: String?
    ): PodcastScriptDto {
        val topic = topicHint?.trim().takeUnless { it.isNullOrEmpty() } ?: "la vida diaria"
        fun line(speaker: String, spanish: String, english: String) =
            PodcastSegmentDto(speaker = speaker, spanishText = spanish, englishText = english)

        val built = listOf(
            line("narrator", "Es una tarde tranquila en el mercado del barrio. Dos amigos, Ana y Luis, caminan y hablan de $topic.", "It's a quiet afternoon at the neighborhood market. Two friends, Ana and Luis, walk and talk about $topic."),
            line("speaker_a", "¡Hola! Hoy caminamos por el mercado y hablamos de $topic. ¡Qué tarde tan bonita!", "Hi! Today we walk through the market and talk about $topic. What a beautiful afternoon!"),
            line("speaker_b", "Sí, pero tengo un problema: no encuentro mi cartera. Creo que la dejé en casa sin querer.", "Yes, but I have a problem: I can't find my wallet. I think I left it at home by accident."),
            line("speaker_a", "No te preocupes. ¿Qué necesitas comprar? Podemos compartir lo que tengo en mi bolsa.", "Don't worry. What do you need to buy? We can share what I have in my bag."),
            line("speaker_b", "Quería manzanas y queso para la cena. Mi hermana viene a visitarme hoy y no quiero llegar sin nada.", "I wanted apples and cheese for dinner. My sister is visiting me today and I don't want to arrive with nothing."),
            line("narrator", "Caminan entre puestos de fruta y flores. De repente, Ana se detiene y mira el suelo.", "They walk between fruit and flower stalls. Suddenly, Ana stops and looks at the floor."),
            line("speaker_a", "¡Mira! Estas manzanas están perfectas. Y el queso de aquel puesto es muy bueno. Yo invito la primera ronda.", "Look! These apples are perfect. And the cheese at that stall is very good. I'll pay for the first round."),
            line("speaker_b", "Gracias, eres muy amable. Oye… espera. ¿Esa cartera en el suelo, junto a la mesa, no es la tuya?", "Thanks, you're very kind. Hey… wait. That wallet on the floor, next to the table, isn't it yours?"),
            line("speaker_a", "¡No puede ser! Es la tuya. La dejaste bajo la silla cuando te ataste el zapato.", "It can't be! It's yours. You left it under the chair when you tied your shoe."),
            line("speaker_b", "¡Qué alegría! Se me cayó sin darme cuenta. Ahora sí puedo pagar la cena y el postre.", "What a relief! It fell without me noticing. Now I can pay for dinner and dessert."),
            line("narrator", "Los dos ríen. Compran la fruta, el queso, y un café para el camino.", "Both laugh. They buy the fruit, the cheese, and a coffee for the road."),
            line("speaker_a", "Al final, un café juntos: esta tarde terminó mucho mejor de lo que empezó.", "In the end, a coffee together: this afternoon ended much better than it started.")
        )
        return PodcastScriptDto(
            title = "Historia de dos amigos · $topic",
            topicTag = topic.take(40),
            segments = built
        )
    }

    open suspend fun generateMicroResponseQuestion(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>
    ): AiResult<MicroResponseQuestionDto> = withContext(aiDispatcher) {
        ensureOpen()
        val prompt = LlmPrompts.microResponseQuestion(focusWords = focusWords, knownWords = knownWords + focusWords)
        runAi {
            generateJsonWithRetry(
                prompt = prompt,
                schemaInstructions = MICRO_QUESTION_SCHEMA_REMINDER,
                maxOutputToken = 160,
                validator = { raw ->
                    LlmOutputParser.parseMicroResponseQuestionLenient(
                        raw = raw,
                        fallbackWord = focusWords.firstOrNull()?.spanish.orEmpty()
                    )
                }
            )
        }
    }

    open suspend fun defineWord(
        word: String,
        knownWords: List<WordEntity>
    ): AiResult<WordDefinitionDto> = withContext(aiDispatcher) {
        ensureOpen()
        val cleaned = word.trim()
        if (cleaned.isEmpty()) {
            return@withContext AiResult.Failure("Cannot define blank word", null, false)
        }
        val prompt = LlmPrompts.wordDefinition(cleaned, knownWords)
        runAi {
            generateJsonWithRetry(
                prompt = prompt,
                schemaInstructions = WORD_DEFINITION_SCHEMA_REMINDER,
                maxOutputToken = 500,
                validator = LlmOutputParser::parseWordDefinition
            )
        }
    }

    open suspend fun generateTutorReply(
        userTranscriptEs: String,
        knownWords: List<WordEntity>,
        focusWords: List<WordEntity>,
        history: List<TutorTurn>
    ): AiResult<TutorReplyDto> = withContext(aiDispatcher) {
        ensureOpen()
        val prompt = LlmPrompts.tutorReply(
            userTranscriptEs = userTranscriptEs,
            knownWords = knownWords + focusWords,
            focusWords = focusWords,
            history = history
        )
        runAi {
            generateJsonWithRetry(
                prompt = prompt,
                schemaInstructions = TUTOR_SCHEMA_REMINDER,
                maxOutputToken = 112,
                validator = LlmOutputParser::parseTutorReplyLenient
            )
        }
    }

    open suspend fun synthesizeSpeech(
        text: String,
        voiceId: String,
        outputWavFile: File
    ): AiResult<File> = withContext(aiDispatcher) {
        ensureOpen()
        val spokenText = text.trim()
        if (spokenText.isEmpty()) {
            return@withContext AiResult.Failure("Cannot synthesize empty speech text", null, false)
        }

        // Incomplete/incompatible Sherpa bundles are NEVER passed to native
        // OfflineTts. Native aborts can kill `:ai`; Android TTS remains available.
        val preferAndroidVoice = appContext != null &&
            SpanishVoicePreferences.engine(appContext) == SpanishVoicePreferences.ENGINE_ANDROID
        if (preferAndroidVoice || !nativeSherpaTtsAvailable()) {
            return@withContext renderWithAndroidSystemTtsOnly(spokenText, outputWavFile)
        }

        outputWavFile.parentFile?.mkdirs()
        if (outputWavFile.exists() && !outputWavFile.delete()) {
            return@withContext AiResult.Failure(
                "Could not replace existing output WAV: ${outputWavFile.absolutePath}",
                null,
                false
            )
        }

        val sherpaResult: AiResult<File> = speechMutex.withLock {
            runAi {
                val tts = ensureTtsOnOwner()
                val sid = resolveSpeakerId(voiceId, tts.numSpeakers(), activeTtsIsKokoro)
                nativeBreadcrumb("TTS_GENERATE")
                val generatedAudio = tts.generate(spokenText, sid, speed = 0.95f)
                if (generatedAudio.samples.isEmpty() || generatedAudio.sampleRate <= 0) {
                    throw LocalAiException("Sherpa-ONNX returned empty audio for synthesized speech")
                }
                // Use the ACTUAL sample rate returned by the TTS backend when writing the PCM16 header.
                WavFileWriter.writePcm16Mono(
                    file = outputWavFile,
                    samples = generatedAudio.samples,
                    sampleRate = generatedAudio.sampleRate
                )
                outputWavFile
            }
        }

        if (sherpaResult is AiResult.Success) return@withContext sherpaResult

        val primaryFailure = sherpaResult as AiResult.Failure
        if (outputWavFile.exists()) outputWavFile.delete()
        safeCloseAndClearTts()

        // Final guaranteed local speech route. If Sherpa Kokoro/Piper is
        // missing, malformed, or throws, Android's installed Spanish voice can
        // still produce real WAV audio. No cloud fallback is used.
        val androidContext = appContext
        if (androidContext != null) {
            val systemRendered = com.localspanish.accelerator.speech.synthesizeWithAndroidSystemTts(
                context = androidContext,
                text = spokenText,
                outputWavFile = outputWavFile
            )
            if (systemRendered && outputWavFile.isFile && outputWavFile.length() > 0L) {
                return@withContext AiResult.Success(outputWavFile)
            }
            if (outputWavFile.exists()) outputWavFile.delete()
        }

        AiResult.Failure(
            message = "Sherpa-ONNX TTS failed and Android system TTS fallback was unavailable/failed. Primary error: ${primaryFailure.message}",
            cause = primaryFailure.cause,
            retryable = true
        )
    }

    private fun safeCloseAndClearTts() {
        val current = safeTts
        safeTts = null
        if (current != null) {
            try { current.close() } catch (_: Throwable) { /* native close must not mask original error */ }
        }
    }

    private suspend fun transcribeSamplesOnOwner(samples: FloatArray, sampleRate: Int): String {
        if (samples.isEmpty()) return ""
        if (sampleRate <= 0) throw LocalAiException("Invalid audio sample rate: $sampleRate")
        val diagnostics = com.localspanish.accelerator.speech.SpeechInputDiagnostics
        // Sherpa feature config is 16 kHz mono for Whisper and Parakeet.
        val at16k = if (sampleRate == 16000) samples.copyOf() else resampleTo16kMono(samples, sampleRate)
        val trimmed = diagnostics.trimSilence(at16k, sampleRate = 16000).let { if (it.isEmpty()) at16k else it }
        val capped = if (trimmed.size > MAX_ASR_SAMPLES) trimmed.copyOf(MAX_ASR_SAMPLES) else trimmed
        val recognizer = ensureAsrOnOwner()
        val first = decodeAsrOnOwner(recognizer, diagnostics.prepareForRecognition(capped, 16000))
        if (first.isNotBlank()) { consecutiveEmptyAsrDecodes = 0; return first }
        // One retry with the raw clip: heavy gain can hurt some models, and short
        // phrases sometimes decode only from unmodified audio.
        val second = decodeAsrOnOwner(recognizer, capped)
        if (second.isNotBlank()) { consecutiveEmptyAsrDecodes = 0; return second }
        // Whisper often needs more tail padding than the clip provides;
        // retry once with 1.5s of silence appended before giving up.
        if (activeAsrModel?.type == AsrModelType.WHISPER) {
            val padded = FloatArray(capped.size + 24_000).also { capped.copyInto(it) }
            val third = decodeAsrOnOwner(recognizer, padded)
            if (third.isNotBlank()) { consecutiveEmptyAsrDecodes = 0; return third }
        }
        consecutiveEmptyAsrDecodes += 1
        // The native recognizer state can degrade after a few decodes (the
        // "works twice, then nothing" symptom). Recreate it once and retry,
        // but only for clips that actually contain voice.
        if (diagnostics.hasVoiceEnergy(capped)) {
            safeAsr?.close()
            safeAsr = null
            activeAsrModel = null
            val fresh = ensureAsrOnOwner()
            val retried = decodeAsrOnOwner(fresh, diagnostics.prepareForRecognition(capped, 16000))
            if (retried.isNotBlank()) { consecutiveEmptyAsrDecodes = 0; return retried }
        }
        return ""
    }

    private fun decodeAsrOnOwner(recognizer: SafeAsrRecognizer, waveform: FloatArray): String {
        nativeBreadcrumb("ASR_CREATE_STREAM")
        val stream = recognizer.createStream()
        try {
            nativeBreadcrumb("ASR_ACCEPT_WAVEFORM")
            stream.acceptWaveform(waveform, 16000)
            nativeBreadcrumb("ASR_DECODE")
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            safeRelease { stream.release() }
        }
    }

    open suspend fun transcribeAudioFile(wavFile: File): AiResult<String> = withContext(aiDispatcher) {
        ensureOpen()
        if (!wavFile.isFile) {
            return@withContext AiResult.Failure(
                "WAV file does not exist: ${wavFile.absolutePath}",
                null,
                false
            )
        }
        speechMutex.withLock {
            runAi {
                val wave = WaveReader.readWave(wavFile.absolutePath)
                transcribeSamplesOnOwner(wave.samples, wave.sampleRate)
            }
        }
    }

    open suspend fun transcribeSamples(samples: FloatArray, sampleRate: Int = 16000): AiResult<String> = withContext(aiDispatcher) {
        ensureOpen()
        speechMutex.withLock {
            runAi {
                transcribeSamplesOnOwner(samples, sampleRate)
            }
        }
    }

    open suspend fun acceptVadWaveform(samples: FloatArray): AiResult<List<FloatArray>> = withContext(aiDispatcher) {
        ensureOpen()
        speechMutex.withLock {
            runAi {
                val vad = ensureVadOnOwner()
                nativeBreadcrumb("VAD_ACCEPT_WAVEFORM")
                vad.acceptWaveform(samples)
                val popped = mutableListOf<FloatArray>()
                while (!vad.empty()) {
                    val segment = vad.front()
                    popped.add(segment.samples.copyOf())
                    vad.pop()
                }
                popped
            }
        }
    }

    open suspend fun isSpeechDetected(): AiResult<Boolean> = withContext(aiDispatcher) {
        ensureOpen()
        runAi {
            ensureVadOnOwner().isSpeechDetected()
        }
    }

    open suspend fun resetVad(): AiResult<Unit> = withContext(aiDispatcher) {
        ensureOpen()
        runAi {
            ensureVadOnOwner().reset()
            Unit
        }
    }

    open suspend fun flushVad(): AiResult<List<FloatArray>> = withContext(aiDispatcher) {
        ensureOpen()
        speechMutex.withLock {
            runAi {
                val vad = ensureVadOnOwner()
                vad.flush()
                val popped = mutableListOf<FloatArray>()
                while (!vad.empty()) {
                    val segment = vad.front()
                    popped.add(segment.samples.copyOf())
                    vad.pop()
                }
                popped
            }
        }
    }

    fun createRealTimeMicTranscriber(
        onSpeechStart: () -> Unit = {},
        onFinalTranscript: (String) -> Unit,
        onError: (Throwable) -> Unit = {}
    ): RealTimeMicTranscriber {
        ensureOpen()
        check(this !is RemoteLocalAiRuntime) {
            "createRealTimeMicTranscriber must not construct Silero VAD in the main process; use remote transcribeSamples/acceptVadWaveform"
        }
        val vadModel = requireReadableFile(
            modelStorageManager.findSileroVadModel(),
            "Silero VAD silero_vad.onnx"
        )
        return RealTimeMicTranscriber(
            vadModelFile = vadModel,
            transcribeSamples = { samples: FloatArray, sampleRate: Int ->
                val result = if (sampleRate == 16000) this.transcribeSamples(samples, sampleRate)
                else this.transcribeSamples(resampleTo16kMono(samples, sampleRate), 16000)
                when (result) {
                    is AiResult.Success -> result.value
                    is AiResult.Failure -> ""
                }
            },
            onSpeechStart = onSpeechStart,
            onFinalTranscript = onFinalTranscript,
            onError = onError
        )
    }

    // ┌─────────────────────────────────────────────────────────────────────┐
    // │ Internal LLM conversation (CPU-only safe inference, crash-proof)          │
    // └─────────────────────────────────────────────────────────────────────┘

    /** Synchronously record the exact native operation before crossing JNI. */
    private fun nativeBreadcrumb(operation: String) {
        val context = appContext ?: return
        try {
            val external = context.getExternalFilesDir("logs")
            val logDir = external ?: context.filesDir.resolve("logs")
            if (!logDir.exists()) logDir.mkdirs()
            val file = File(logDir, "last_native_op.txt")
            val payload = buildString {
                append(operation)
                append("\npid=").append(android.os.Process.myPid())
                append("\ntimeMs=").append(System.currentTimeMillis())
                append("\n")
            }.toByteArray(Charsets.UTF_8)
            java.io.FileOutputStream(file, false).use { output ->
                output.write(payload)
                output.flush()
                output.fd.sync()
            }
        } catch (_: Throwable) {
            // Breadcrumb logging must never prevent or replace a native call.
        }
    }

    private suspend fun <T> generateJsonWithRetry(
        prompt: String,
        schemaInstructions: String,
        maxOutputToken: Int,
        validator: (String) -> T
    ): T {
        val firstRaw = sendConversationPromptOnOwner(prompt, maxOutputToken)
        val firstFailure: MalformedAiOutputException = try {
            return validator(firstRaw)
        } catch (e: MalformedAiOutputException) {
            e
        }

        val invalidExcerpt = firstRaw.take(2400)
        val retryPrompt = """
$prompt

CORRECTION_RETRY:
The previous response could not be used. Error: ${firstFailure.message}

PREVIOUS_INVALID_RESPONSE:
$invalidExcerpt

Return ONLY a corrected JSON object. Do not include markdown fences or prose outside JSON.
$schemaInstructions
""".trimIndent()

        val retryRaw = sendConversationPromptOnOwner(retryPrompt, maxOutputToken)
        return try {
            validator(retryRaw)
        } catch (e: MalformedAiOutputException) {
            throw LocalAiException(
                "Local LLM produced malformed output after one retry: ${e.message}",
                e
            )
        }
    }

    private fun sendConversationPromptOnOwner(
        prompt: String,
        maxOutputToken: Int
    ): String {
        // Hard cap prompt size to keep Binder/engine memory bounded (defense-in-depth;
        // RemoteLocalAiRuntime also caps IPC payloads to < 64 KB).
        val safePrompt = if (prompt.length <= MAX_PROMPT_CHARS) prompt else prompt.take(MAX_PROMPT_CHARS)
        // Any native construction / inference throwable invalidates this engine;
        // close safely + clear it, then let `runAi` return a clean AiResult.Failure.
        val engine = ensureLlmOnOwner()
        var conversation: SafeConversation? = null
        return try {
            nativeBreadcrumb("LLM_CREATE_CONVERSATION")
            conversation = SafeConversation(
                engine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(
                            LlmPrompts.SPANISH_SYSTEM_INSTRUCTION.trimIndent() + """

                            Conversation style for this product: reply in natural, everyday spoken Spanish in 1-2 short sentences, about 18 words total maximum. Be warm + concise; include at most one tiny recast. Return only the requested JSON object.
                            """.trimIndent()
                        ),
                        maxOutputToken = maxOutputToken,
                        // Structured prompts need low-temperature, deterministic output.
                        // Small Qwen/Gemma builds also follow JSON better with thinking off.
                        samplerConfig = SamplerConfig(
                            topK = 40,
                            topP = 0.9,
                            temperature = 0.4,
                            seed = 0
                        ),
                        thinkingConfig = ThinkingConfig(enableThinking = false)
                    )
                )
            )
            nativeBreadcrumb("LLM_SEND_MESSAGE")
            conversation!!.sendMessage(safePrompt)
        } catch (e: Throwable) {
            safeCloseAndClear(engine.wrappedEngine)
            throw LocalAiException("LiteRT-LM inference failed: ${e.message}", e)
        } finally {
            conversation?.close()
        }
    }

    /**
     * Builds a LiteRT-LM engine with `Backend.CPU()` only. Any `Throwable`,
     * including JNI/native `LinkageError`s, is caught, the failed engine is
     * safely closed + cleared, and a clean `AiResult.Failure` can be returned.
     * Context size remains model-managed rather than forcing `maxNumTokens`.
     */
    private fun ensureLlmOnOwner(): SafeEngine {
        safeEngine?.let { return it }

        val modelFile = requireValidLitertLmModel(
            modelStorageManager.findLlmModel()
                ?: throw ModelMissingException("No quantized .litertlm LLM model found in app models or shared Download/spanish_ai_models"),
            "LLM model"
        )

        val cacheDir = modelStorageManager.cacheDir.absolutePath
        modelStorageManager.cacheDir.mkdirs()

        // CPU only on Pixel 9 Pro XL. Automatic GPU fallback can enter broken
        // vendor OpenCL paths; process isolation protects the UI, but safe CPU
        // inference is preferred. Leave context sizing to model metadata.
        var created: Engine? = null
        try {
            nativeBreadcrumb("LLM_INIT")
            created = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir
                )
            )
            created.initialize()
            val wrapped = SafeEngine(created)
            safeEngine = wrapped // assign only after initialize() succeeds
            return wrapped
        } catch (t: Throwable) {
            safeCloseAndClear(created)
            throw LocalAiException(
                "Failed to initialize LiteRT-LM engine for ${modelFile.absolutePath}: ${t.message}",
                t
            )
        }
    }

    // ┌─────────────────────────────────────────────────────────────────────┐
    // │ Sherpa-ONNX TTS / ASR / VAD — paths validated before native JNI     │
    // └─────────────────────────────────────────────────────────────────────┘

    private fun ensureTtsOnOwner(): SafeTts {
        safeTts?.let { return it }

        val piperFirst = modelStorageManager.isPreferPiper()
        activeTtsIsKokoro = false
        val ttsConfig = if (piperFirst) {
            findPiperConfigOnOwner() ?: run {
                activeTtsIsKokoro = true
                findKokoroConfigOnOwner()
            }
        } else {
            findKokoroConfigOnOwner()?.also { activeTtsIsKokoro = true } ?: findPiperConfigOnOwner()
        } ?: throw ModelMissingException("No Kokoro or Piper Spanish TTS model found")

        val created = try {
            nativeBreadcrumb("TTS_INIT")
            OfflineTts(assetManager = null, config = ttsConfig)
        } catch (t: Throwable) {
            throw LocalAiException("Failed to create Sherpa-ONNX offline TTS", t)
        }
        val wrapped = SafeTts(created)
        safeTts = wrapped
        return wrapped
    }

    /** Complete + readable native Sherpa bundle check; incomplete models never reach JNI. */
    private fun nativeSherpaTtsAvailable(): Boolean {
        if (modelStorageManager.isBypassNativeSherpaTts()) return false
        val piperFirst = modelStorageManager.isPreferPiper()
        return if (piperFirst) {
            runCatching { findPiperConfigOnOwner() != null }.getOrDefault(false) ||
                runCatching { findKokoroConfigOnOwner() != null }.getOrDefault(false)
        } else {
            runCatching { findKokoroConfigOnOwner() != null }.getOrDefault(false) ||
                runCatching { findPiperConfigOnOwner() != null }.getOrDefault(false)
        }
    }

    private suspend fun renderWithAndroidSystemTtsOnly(spokenText: String, outputWavFile: File): AiResult<File> {
        val context = appContext
            ?: return AiResult.Failure("Sherpa TTS unavailable and Android system TTS has no Android context", null, true)
        outputWavFile.parentFile?.mkdirs()
        if (outputWavFile.exists() && !outputWavFile.delete()) {
            return AiResult.Failure("Could not replace existing output WAV: ${outputWavFile.absolutePath}", null, true)
        }
        val rendered = com.localspanish.accelerator.speech.synthesizeWithAndroidSystemTts(
            context = context,
            text = spokenText,
            outputWavFile = outputWavFile
        )
        return if (rendered && outputWavFile.isFile && outputWavFile.length() > 0L) {
            AiResult.Success(outputWavFile)
        } else {
            if (outputWavFile.exists()) outputWavFile.delete()
            AiResult.Failure("Sherpa TTS skipped/unavailable and Android system TTS synthesis failed", null, true)
        }
    }

    private fun requireReadableFile(file: File?, what: String): File {
        check(isReadableNonEmpty(file)) {
            "Model file missing or unreadable: $what (${file?.absolutePath ?: "null"})"
        }
        return file!!
    }

    private fun isReadableNonEmpty(file: File?): Boolean =
        file != null && file.isFile && file.canRead() && file.length() > 0L

    /** Reject truncated, placeholder, HTML-error, or otherwise invalid LLM files before JNI. */
    private fun requireValidLitertLmModel(file: File?, what: String): File {
        val checked = requireReadableFile(file, what)
        val minimumBytes = 50L * 1024L * 1024L
        check(checked.length() >= minimumBytes) {
            "LiteRT-LM model is too small or truncated: ${checked.absolutePath} (${checked.length()} bytes; expected >= $minimumBytes)"
        }
        val prefix = try {
            checked.inputStream().use { input ->
                val bytes = ByteArray(512)
                val read = input.read(bytes).coerceAtLeast(0)
                String(bytes, 0, read, Charsets.UTF_8).trimStart()
            }
        } catch (t: Throwable) {
            throw LocalAiException("Could not inspect LiteRT-LM model header: ${checked.absolutePath}", t)
        }
        check(!prefix.startsWith("<html", ignoreCase = true) && !prefix.startsWith("<!DOCTYPE", ignoreCase = true)) {
            "LiteRT-LM model contains HTML, not a native model: ${checked.absolutePath}"
        }
        return checked
    }

    private fun findKokoroConfigOnOwner(): OfflineTtsConfig? {
        val dir = modelStorageManager.findKokoroDir() ?: return null
        val model = requireReadableFile(kokoroModelFile(dir), "Kokoro model.onnx")
        val voices = requireReadableFile(File(dir, "voices.bin"), "Kokoro voices.bin")
        val tokens = requireReadableFile(File(dir, "tokens.txt"), "Kokoro tokens.txt")
        val lexiconPaths = kokoroLexiconPaths(dir)
        // Kokoro Spanish uses espeak lexicon assets; don't enter native init
        // when required companion lexicon data is incomplete.
        check(lexiconPaths.isNotEmpty()) { "Kokoro lexicon.txt / lexicon-es.txt missing or unreadable in ${dir.absolutePath}" }
        val lexicon = lexiconPaths.joinToString(",")

        return OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = model.absolutePath,
                    voices = voices.absolutePath,
                    tokens = tokens.absolutePath,
                    lexicon = lexicon,
                    lang = "es",
                    lengthScale = 1.0f
                ),
                numThreads = 3,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
    }

    private fun findPiperConfigOnOwner(): OfflineTtsConfig? {
        val dir = modelStorageManager.findPiperDir() ?: return null
        val model = requireReadableFile(piperModelFile(dir), "Piper model.onnx")
        val tokens = requireReadableFile(File(dir, "tokens.txt"), "Piper tokens.txt")
        val espeakDataDir = resolveEspeakDataDir(dir)
            ?: throw LocalAiException(
                "Piper espeak-ng-data is missing/invalid; expected readable espeak-ng-data/phontab " +
                    "(or espeak-ng-data/espeak-ng-data/phontab). Runtime will use Android TTS fallback."
            )
        requireReadableFile(File(espeakDataDir, "phontab"), "Piper espeak-ng-data phontab")

        return OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = model.absolutePath,
                    tokens = tokens.absolutePath,
                    dataDir = espeakDataDir.absolutePath,
                    lexicon = piperLexicon(dir)
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
    }

    private fun ensureAsrOnOwner(): SafeAsrRecognizer {
        val model = modelStorageManager.findAsrModel()
            ?: throw ModelMissingException("No Whisper or Parakeet ASR model found")

        val existing = safeAsr
        if (existing != null && activeAsrModel == model) return existing
        if (existing != null) {
            existing.close()
            safeAsr = null
            activeAsrModel = null
        }

        val config = when (model.type) {
            AsrModelType.PARAKEET_TRANSDUCER -> OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = requireReadableFile(model.encoder, "Parakeet encoder").absolutePath,
                        decoder = requireReadableFile(model.decoder, "Parakeet decoder").absolutePath,
                        joiner = requireReadableFile(model.joiner, "Parakeet joiner").absolutePath
                    ),
                    tokens = requireReadableFile(model.tokens, "Parakeet tokens").absolutePath,
                    numThreads = 4,
                    debug = false,
                    provider = "cpu",
                    modelType = "nemo_transducer"
                ),
                decodingMethod = "greedy_search"
            )
            AsrModelType.WHISPER -> OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = requireReadableFile(model.encoder, "Whisper encoder").absolutePath,
                        decoder = requireReadableFile(model.decoder, "Whisper decoder").absolutePath,
                        // English-only checkpoints (*.en*) need "en"; multilingual
                        // models transcribe Spanish with "es".
                        language = whisperLanguageFor(model),
                        task = "transcribe",
                        tailPaddings = 1000
                    ),
                    tokens = requireReadableFile(model.tokens, "Whisper tokens").absolutePath,
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                ),
                decodingMethod = "greedy_search"
            )
        }

        val created = try {
            nativeBreadcrumb("ASR_INIT")
            OfflineRecognizer(assetManager = null, config = config)
        } catch (t: Throwable) {
            throw LocalAiException("Failed to create Sherpa-ONNX offline ASR recognizer", t)
        }
        val wrapped = SafeAsrRecognizer(created)
        safeAsr = wrapped
        activeAsrModel = model
        return wrapped
    }

    private fun whisperLanguageFor(model: AsrModel): String {
        // English-only Whisper checkpoints are named like "whisper-tiny.en-encoder.onnx".
        val names = listOfNotNull(model.encoder?.name, model.decoder?.name, model.tokens.name)
            .joinToString(" ")
            .lowercase()
        return if (Regex("(^|[._-])en([._-]|$)").containsMatchIn(names)) "en" else "es"
    }

    private fun ensureVadOnOwner(): SafeVad {
        safeVad?.let { return it }
        val vadModel = requireReadableFile(
            modelStorageManager.findSileroVadModel(),
            "Silero VAD silero_vad.onnx"
        )
        val created = try {
            nativeBreadcrumb("VAD_INIT")
            com.k2fsa.sherpa.onnx.Vad(
                assetManager = null,
                config = com.k2fsa.sherpa.onnx.VadModelConfig(
                    sileroVadModelConfig = com.k2fsa.sherpa.onnx.SileroVadModelConfig(
                        model = vadModel.absolutePath,
                        // Slightly more permissive than the Silero default so a
                        // short, soft 1-2 second answer is not gated out.
                        threshold = 0.35f,
                        minSilenceDuration = 0.25f,
                        minSpeechDuration = 0.2f,
                        windowSize = 512,
                        maxSpeechDuration = 30.0f
                    ),
                    sampleRate = 16000,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false
                )
            )
        } catch (t: Throwable) {
            throw LocalAiException("Failed to create Sherpa-ONNX Silero VAD", t)
        }
        val wrapped = SafeVad(created)
        safeVad = wrapped
        return wrapped
    }

    private fun kokoroModelFile(dir: File): File? {
        return listOf(File(dir, "model.onnx"), File(dir, "model.int8.onnx")).firstOrNull { isReadableNonEmpty(it) }
    }

    private fun kokoroLexiconPaths(dir: File): List<String> {
        val preferred = listOf(
            "lexicon-es.txt",
            "lexicon-en.txt",
            "lexicon-us-en.txt",
            "lexicon-zh.txt",
            "lexicon.txt"
        ).map { File(dir, it) }.filter { isReadableNonEmpty(it) }

        if (preferred.isNotEmpty()) return preferred.map { it.absolutePath }
        return dir.listFiles { f -> f.isFile && f.name.startsWith("lexicon-") && f.name.endsWith(".txt") }
            ?.filter { isReadableNonEmpty(it) }
            ?.sortedBy { it.name }
            ?.map { it.absolutePath }
            .orEmpty()
    }

    /** Find `phontab`, repairing archives extracted as `espeak-ng-data/espeak-ng-data`. */
    private fun resolveEspeakDataDir(dir: File): File? {
        val outer = File(dir, "espeak-ng-data")
        val inner = File(outer, "espeak-ng-data")
        return listOf(outer, inner, File(inner, "espeak-ng-data"))
            .firstOrNull { candidate ->
                candidate.isDirectory && isReadableNonEmpty(File(candidate, "phontab"))
            }
    }

    private fun piperModelFile(dir: File): File? {
        val children = dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx") }.orEmpty()
            .filter { isReadableNonEmpty(it) }
        return children.firstOrNull { isReadableNonEmpty(File(it.absolutePath + ".json")) }
    }

    private fun piperLexicon(dir: File): String {
        val candidates = listOf(
            File(dir, "lexicon.txt"),
            File(dir, "lexicon-es.txt"),
            File(dir, "es-lexicon.txt"),
            File(dir, "lexicon-es-mx.txt")
        )
        return candidates.firstOrNull { isReadableNonEmpty(it) }?.absolutePath.orEmpty()
    }

    private fun resolveSpeakerId(voiceId: String, numSpeakers: Int, isKokoro: Boolean): Int {
        val upperBound = (numSpeakers - 1).coerceAtLeast(0)
        val normalized = voiceId.trim().lowercase()
            .removePrefix("sid:")
            .removePrefix("speaker:")
            .removePrefix("voice:")

        normalized.toIntOrNull()?.let { return it.coerceIn(0, upperBound) }

        // Kokoro multi-lang voices: index 28 = ef_dora (warm Spanish female),
        // 29 = em_alex (Spanish male). Never fall back to 0 (English female).
        val kokoroFemale = if (upperBound >= 28) 28 else 0
        val kokoroMale = if (upperBound >= 29) 29 else 1
        val requested = when (normalized) {
            "female", "f", "woman", "female_es", "spanish_female", "dora", "ef_dora" ->
                if (isKokoro) kokoroFemale else 0
            "male", "m", "man", "male_es", "spanish_male", "alex", "em_alex", "em_santa" ->
                if (isKokoro) kokoroMale else 1
            "narrator", "tutor" -> if (isKokoro) kokoroFemale else 0
            else -> if (isKokoro) kokoroFemale else 0
        }
        return requested.coerceIn(0, upperBound)
    }

    private fun safeCloseAndClear(engine: Engine?) {
        if (engine != null) {
            try {
                engine.close()
            } catch (_: Throwable) {
                // Native close can throw on partially initialized / already closed engines.
            }
        }
        safeEngine = null
    }

    private fun safeRelease(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Sherpa-ONNX release/delete can report already released native resources.
        }
    }

    private fun ensureOpen() {
        check(!closed.get()) { "LocalAiRuntime is closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return

        runBlocking {
            withContext(aiDispatcher) {
                safeEngine?.close()
                safeEngine = null
                safeTts?.close()
                safeTts = null
                safeAsr?.close()
                safeAsr = null
                safeVad?.close()
                safeVad = null
                activeAsrModel = null
            }
        }
    }

    companion object {
        /** Hard cap on prompt size sent to LiteRT-LM (defense-in-depth; IPC also caps payloads). */
        private const val MAX_PROMPT_CHARS = 12_000

        /** Small on-device models often return 4-5 turns; 4 still makes a complete mini-dialogue. */
        private const val MIN_PODCAST_SEGMENTS = 4

        /** ASR decode cap: 30 s at 16 kHz keeps worst-case latency bounded. */
        private const val MAX_ASR_SAMPLES = 16_000 * 30
        private const val SENTENCE_SCHEMA_REMINDER =
            "Reply ONLY with valid JSON, no <think> tags: {\"sentences\":[{\"spanish\":\"...\",\"english\":\"...\",\"grammarNote\":\"...\",\"knownRatioPercent\":90,\"targetWordUsed\":true}]}. Required fields are spanish and english strings."

        private const val PODCAST_SCHEMA_REMINDER =
            "Reply ONLY with valid JSON, no  thinking tags: {\"title\":\"...\",\"topicTag\":\"...\",\"segments\":[{\"role\":\"narrator\",\"spanish\":\"...\",\"english\":\"...\"},{\"role\":\"speaker_a\",\"spanish\":\"...\",\"english\":\"...\"},{\"role\":\"speaker_b\",\"spanish\":\"...\",\"english\":\"...\"}]}. " +
                "6-10 turns (4 minimum). It is a coherent story: the narrator sets the scene, then speaker_a and speaker_b talk. Every turn must answer or react to the previous turn, stay in the same place and problem, and never list vocabulary words."

        private const val TUTOR_SCHEMA_REMINDER =
            "Reply ONLY with valid JSON, no <think> tags: {\"replySpanish\":\"...\",\"correctionSpanish\":null,\"explanationShort\":null,\"englishGloss\":null}. replySpanish must have 1-2 sentences."

        private const val MICRO_QUESTION_SCHEMA_REMINDER =
            "Reply ONLY with valid JSON, no <think> tags: {\"questionSpanish\":\"¿...?\",\"englishGloss\":null}. Exactly one Spanish question sentence."

        private const val WORD_DEFINITION_SCHEMA_REMINDER =
            "Reply ONLY with valid JSON, no <think> tags: {\"word\":\"...\",\"english\":\"...\",\"exampleSpanish\":\"...\",\"exampleEnglish\":\"...\"}."
    }
}

private class SafeEngine(private val engine: Engine) : AutoCloseable {
    private val isClosed = AtomicBoolean(false)
    val wrappedEngine: Engine = engine

    fun createConversation(config: ConversationConfig): Conversation {
        check(!isClosed.get()) { "Engine is closed" }
        return engine.createConversation(config)
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                engine.close()
            } catch (_: Throwable) {
                // Close runs at most once; LiteRT-LM reports already-closed/uninitialized state.
            }
        }
    }
}

class SafeConversation(private val conversation: Conversation) : AutoCloseable {
    private val isClosed = AtomicBoolean(false)

    fun sendMessage(text: String): String {
        check(!isClosed.get()) { "Conversation is closed" }
        val response: Message = conversation.sendMessage(text = text)
        return response.contents.toString()
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                conversation.close()
            } catch (_: Throwable) {
                // Close runs at most once; LiteRT-LM reports already-closed conversations.
            }
        }
    }
}

private class SafeTts(private val tts: OfflineTts) : AutoCloseable {
    private val isClosed = AtomicBoolean(false)

    data class Audio(val samples: FloatArray, val sampleRate: Int)

    fun numSpeakers(): Int = tts.numSpeakers()

    fun generate(text: String, sid: Int, speed: Float): Audio {
        check(!isClosed.get()) { "TTS is closed" }
        val generated = tts.generate(text = text, sid = sid, speed = speed)
        return Audio(generated.samples, generated.sampleRate)
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                tts.release()
            } catch (_: Throwable) {
                // Sherpa-ONNX release can throw if native resources were already released.
            }
        }
    }
}

private class SafeAsrRecognizer(private val recognizer: OfflineRecognizer) : AutoCloseable {
    private val isClosed = AtomicBoolean(false)

    fun createStream() = recognizer.createStream()
    fun decode(stream: com.k2fsa.sherpa.onnx.OfflineStream) = recognizer.decode(stream)
    fun getResult(stream: com.k2fsa.sherpa.onnx.OfflineStream) = recognizer.getResult(stream)

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                recognizer.release()
            } catch (_: Throwable) {
                // Sherpa-ONNX release can throw if native resources were already released.
            }
        }
    }
}

private class SafeVad(private val vad: com.k2fsa.sherpa.onnx.Vad) : AutoCloseable {
    private val isClosed = AtomicBoolean(false)

    fun acceptWaveform(samples: FloatArray) = vad.acceptWaveform(samples)
    fun empty(): Boolean = vad.empty()
    fun pop() = vad.pop()
    fun front() = vad.front()
    fun isSpeechDetected(): Boolean = vad.isSpeechDetected()
    fun reset() = vad.reset()
    fun flush() = vad.flush()

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                vad.release()
            } catch (_: Throwable) {
                // Sherpa-ONNX release can throw if native resources were already released.
            }
        }
    }
}

fun resampleTo16kMono(samples: FloatArray, sampleRate: Int): FloatArray {
    if (samples.isEmpty() || sampleRate <= 0) return FloatArray(0)
    if (sampleRate == 16000) return samples.copyOf()
    val ratio = sampleRate.toDouble() / 16000.0
    val outputSize = (samples.size / ratio).toInt().coerceAtLeast(1)
    val output = FloatArray(outputSize)
    for (i in output.indices) {
        val sourceIndex = (i * ratio).toInt().coerceIn(0, samples.lastIndex)
        output[i] = samples[sourceIndex]
    }
    return output
}
