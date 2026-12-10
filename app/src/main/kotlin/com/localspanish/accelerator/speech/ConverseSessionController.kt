package com.localspanish.accelerator.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.data.repository.MistakeLogRepository
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiException
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.TutorRole
import com.localspanish.accelerator.domain.ai.TutorTurn
import com.localspanish.accelerator.domain.text.SentenceChunker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

enum class ConversePhase(val title: String) {
    LISTENING("Listening"),
    THINKING("Thinking Locally"),
    SPEAKING("Speaking"),
    PAUSED("Paused")
}

enum class ConverseScenario(val title: String, val promptHint: String) {
    EVERYDAY_ERRANDS("Everyday Errands", "Ask about shopping, errands, schedules, prices, or appointments in everyday adult life."),
    TRAVEL_FOOD("Travel & Food", "Ask about travel, restaurants, hotels, directions, food, or ordering in everyday adult situations."),
    FAMILY_WEEKEND("Family & Weekend", "Ask about weekend plans, family, home, outings, chores, or visiting friends."),
    FREE_CHAT("Free Chat", "Have a relaxed everyday conversation; follow the student's lead.")
}

data class ConverseSubtitle(
    val id: Long,
    val role: TutorRole,
    val spanishText: String,
    val englishGloss: String? = null,
    val recastSpanish: String? = null,
    val explanationShort: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class ConverseUiState(
    val phase: ConversePhase = ConversePhase.PAUSED,
    val active: Boolean = false,
    val muted: Boolean = false,
    val scenario: ConverseScenario = ConverseScenario.EVERYDAY_ERRANDS,
    val history: List<TutorTurn> = emptyList(),
    val subtitles: List<ConverseSubtitle> = emptyList(),
    val showSubtitles: Boolean = false,   // hidden by default; expandable swipe-up drawer
    val lastReplySpanish: String = "",
    val currentTranscript: String? = null,
    val error: String? = null,
    val sessionStartedAt: Long? = null,
    val listeningSeconds: Int = 0,
    val speakingSeconds: Int = 0,
    val mistakesLoggedThisCall: Int = 0
)

data class ConverseCallSummary(
    val scenario: ConverseScenario,
    val turnsCompleted: Int,
    val listeningSeconds: Int,
    val speakingSeconds: Int,
    val mistakes: List<MistakeLogEntity>,
    val mistakesLoggedThisCall: Int,
    val elapsedSeconds: Int
)

class ConverseSessionController(
    private val runtime: LocalAiRuntime,
    private val scope: CoroutineScope,
    private val knownWordsProvider: suspend () -> List<WordEntity>,
    private val focusWordsProvider: suspend () -> List<WordEntity>,
    private val mistakeLogRepository: MistakeLogRepository,
    private val mistakeLogDao: com.localspanish.accelerator.data.db.MistakeLogDao,
    private val dailyMetricsRepository: com.localspanish.accelerator.data.repository.DailyMetricsRepository? = null,
    private val tempDir: File,
    private val appContext: android.content.Context? = null
) : AutoCloseable {

    private val _state = MutableStateFlow(ConverseUiState())
    val state: StateFlow<ConverseUiState> = _state.asStateFlow()

    private val closed = AtomicBoolean(false)
    @Volatile private var active = false
    @Volatile private var micRunning = false
    @Volatile private var turnInProgress = false
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var micJob: Job? = null
    private var sessionId: String = UUID.randomUUID().toString()
    private var sessionStartedAtMs: Long = 0L
    private val currentTurnSamples = mutableListOf<Float>() // always read/write inside synchronized(currentTurnSamples)
    private var listeningMillisAccumulated = 0.0
    private var subtitleId = 0L
    private val audioPlayer = SentenceAudioPlayer()

    fun start() {
        if (closed.get() || active) return
        active = true
        sessionStartedAtMs = System.currentTimeMillis()
        sessionId = UUID.randomUUID().toString()
        listeningMillisAccumulated = 0.0
        _state.update {
            it.copy(
                active = true,
                error = null,
                sessionStartedAt = sessionStartedAtMs,
                phase = ConversePhase.PAUSED,
                listeningSeconds = 0,
                speakingSeconds = 0,
                mistakesLoggedThisCall = 0
            )
        }
        AudioFocusCoordinator.pausePodcasts()
        runtimeResetVad()
        startListening()
    }

    fun startListening() {
        if (closed.get() || !active || micJob?.isActive == true || _state.value.phase == ConversePhase.PAUSED && !active) return
        if (_state.value.phase == ConversePhase.PAUSED && active) _state.update { it.copy(phase = ConversePhase.LISTENING) }
        if (_state.value.muted) {
            _state.update { it.copy(phase = ConversePhase.LISTENING) }
            return
        }

        _state.update { it.copy(phase = ConversePhase.LISTENING) }
        startMicLoop()
    }

    fun setScenario(scenario: ConverseScenario) {
        _state.update { it.copy(scenario = scenario) }
    }

    fun setMuted(muted: Boolean) {
        _state.update { it.copy(muted = muted) }
        if (muted) {
            clearCurrentTurnSamples()
            runtimeResetVad()
        }
    }

    fun toggleMuted() = setMuted(!_state.value.muted)
    fun toggleSubtitles() = _state.update { it.copy(showSubtitles = !it.showSubtitles) }

    fun reportError(message: String) {
        val clean = message.ifBlank { "Conversation operation failed; retry." }
        recordCrash(LocalAiException(clean), "ConverseSessionController.reportError")
        _state.update { it.copy(error = clean) }
    }
    fun setShowSubtitles(show: Boolean) = _state.update { it.copy(showSubtitles = show) }

    fun onTapToInterruptOrSend() {
        if (closed.get()) return
        when (_state.value.phase) {
            ConversePhase.SPEAKING -> interruptSpeaking()
            ConversePhase.LISTENING -> sendEarly()
            ConversePhase.THINKING -> interruptSpeaking()
            ConversePhase.PAUSED -> start()
        }
    }

    fun interruptSpeaking() {
        if (_state.value.phase != ConversePhase.SPEAKING && _state.value.phase != ConversePhase.THINKING) return
        audioPlayer.stop()
        val job = micJob
        micJob = null
        job?.cancel()
        _state.update { it.copy(phase = ConversePhase.LISTENING) }
        if (active && !_state.value.muted) startListening()
    }

    fun sendEarly() {
        if (!active || _state.value.phase != ConversePhase.LISTENING) return
        scope.launch {
            try {
                sendEarlyInternal()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recoverConversationFailure(t, "ConverseSessionController.sendEarly")
            }
        }
    }

    /** Manual "Done speaking / Send turn" trigger from UI. */
    fun sendCurrentTurn() = sendEarly()

    /**
     * Text/dictation turn: lets Converse stay functional even when the mic or
     * on-device ASR is unavailable. Runs the same tutor-reply + TTS pipeline.
     */
    fun sendTextTurn(text: String) {
        val clean = text.trim()
        if (!active || clean.isEmpty() || closed.get()) return
        if (turnInProgress) {
            _state.update { it.copy(error = "Tutor is still replying. Wait a moment, then send again.") }
            return
        }
        val interruptedMicJob = micJob
        micJob = null
        interruptedMicJob?.cancel()
        micRunning = false
        stopMic()
        clearCurrentTurnSamples()
        scope.launch {
            try {
                handleUserTranscript(clean.take(400), fromText = true)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recoverConversationFailure(t, "ConverseSessionController.sendTextTurn")
            }
        }
    }

    private suspend fun sendEarlyInternal() {
        if (turnInProgress) {
            _state.update { it.copy(error = "Tutor is still replying. Wait a moment, then send again.") }
            return
        }
        val interruptedMicJob = micJob
        micJob = null
        interruptedMicJob?.cancel()
        micRunning = false
        stopMic()
        val flushed = when (val result = runtime.flushVad()) {
            is AiResult.Success -> result.value
            is AiResult.Failure -> {
                recordCrash(LocalAiException(result.message, result.cause), "ConverseSessionController.flushVad")
                emptyList()
            }
        }
        val currentSamples = synchronized(currentTurnSamples) {
            val copy = currentTurnSamples.toFloatArray()
            currentTurnSamples.clear()
            copy
        }
        val samples = when {
            currentSamples.isNotEmpty() -> currentSamples
            flushed.isNotEmpty() -> flushed.first()
            else -> FloatArray(0)
        }
        if (samples.isEmpty()) {
            _state.update {
                it.copy(
                    phase = ConversePhase.LISTENING,
                    error = "No audio captured yet. Speak, then tap Done speaking."
                )
            }
            startListening()
            return
        }
        // Never discard a non-empty turn for low RMS: quiet speech is
        // normalized inside the ASR path. Only genuinely silent clips are
        // rejected, with a visible hint instead of a silent return.
        if (!SpeechInputDiagnostics.hasVoiceEnergy(samples)) {
            _state.update {
                it.copy(
                    phase = ConversePhase.LISTENING,
                    error = "Microphone heard almost nothing. Move closer and speak, then tap Done speaking."
                )
            }
            startListening()
            return
        }
        processSpeechSegment(samples)
    }

    fun pause() {
        micRunning = false
        stopMic()
        audioPlayer.stop()
        micJob?.cancel()
        micJob = null
        clearCurrentTurnSamples()
        runtimeResetVad()
        _state.update { it.copy(phase = ConversePhase.PAUSED) }
    }

    fun resume() {
        if (closed.get()) return
        if (!active) start() else startListening()
    }

    fun replayLastReply() {
        val reply = _state.value.lastReplySpanish.trim()
        if (reply.isEmpty() || closed.get()) return
        scope.launch {
            try {
                val interruptedMicJob = micJob
                micJob = null
                interruptedMicJob?.cancel()
                stopMic()
                audioPlayer.stop()
                _state.update { it.copy(phase = ConversePhase.SPEAKING) }
                speakReplyChunked(reply, restartListening = active && !_state.value.muted)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recoverConversationFailure(t, "ConverseSessionController.replayLastReply")
            }
        }
    }

    suspend fun endCall(): ConverseCallSummary {
        val summary = buildCallSummary()
        stopEverything()
        _state.update { it.copy(phase = ConversePhase.PAUSED, active = false) }
        active = false

        val elapsedSeconds = summary.elapsedSeconds
        val listeningSeconds = _state.value.listeningSeconds
        val speakingSeconds = _state.value.speakingSeconds
        persistConverseProgress("recordSessionCompleted") { dailyMetricsRepository?.recordSessionCompleted(wordsMastered = 0) }
        persistConverseProgress("addListeningSeconds") { dailyMetricsRepository?.addListeningSeconds(listeningSeconds) }
        persistConverseProgress("addSpeakingSeconds") { dailyMetricsRepository?.addSpeakingSeconds(speakingSeconds) }
        _state.update { it.copy(listeningSeconds = listeningSeconds, speakingSeconds = speakingSeconds) }
        return summary.copy(elapsedSeconds = elapsedSeconds)
    }

    private suspend fun persistConverseProgress(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "ConverseSessionController.$label")
            _state.update { it.copy(error = "Conversation completed; one progress update needs retry. Diagnostics saved.") }
        }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try {
            val log = appContext?.let { CrashLog.init(it.applicationContext) } ?: CrashLog.get()
            log?.record(throwable, tag)
        } catch (_: Throwable) { /* diagnostics cannot end a session */ }
    }

    private fun recoverConversationFailure(throwable: Throwable, tag: String) {
        recordCrash(throwable, tag)
        _state.update { it.copy(error = throwable.message ?: "Conversation reply failed safely; retry.", phase = ConversePhase.LISTENING) }
        if (active && !_state.value.muted && _state.value.phase != ConversePhase.PAUSED) startListening()
    }

    suspend fun buildCallSummary(): ConverseCallSummary {
        val startedAt = sessionStartedAtMs.takeIf { it > 0 } ?: System.currentTimeMillis()
        val elapsedSeconds = ((System.currentTimeMillis() - startedAt) / 1000L).toInt().coerceAtLeast(0)
        val mistakes = try {
            mistakeLogDao.getRecentForScreen(sourceScreen = "Converse", count = 200)
                .filter { it.createdAt >= startedAt }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "ConverseSessionController.buildCallSummary")
            emptyList()
        }

        return ConverseCallSummary(
            scenario = _state.value.scenario,
            turnsCompleted = _state.value.history.count { it.role == TutorRole.USER },
            listeningSeconds = _state.value.listeningSeconds,
            speakingSeconds = _state.value.speakingSeconds,
            mistakes = mistakes,
            mistakesLoggedThisCall = mistakes.size,
            elapsedSeconds = elapsedSeconds
        )
    }

    @SuppressLint("MissingPermission") // Caller checks/requests RECORD_AUDIO before starting.
    private fun startMicLoop() {
        if (micJob?.isActive == true || micRunning || !active || _state.value.muted || closed.get()) return

        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            _state.update { it.copy(error = "AudioRecord min buffer query failed: $minBuffer", phase = ConversePhase.PAUSED) }
            return
        }

        val audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, WINDOW_SIZE * 4)
            )
        } catch (t: Throwable) {
            recordCrash(t, "ConverseSessionController.AudioRecord.create")
            _state.update { it.copy(error = t.message ?: "Microphone failed", phase = ConversePhase.PAUSED) }
            return
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            stopAudioRecordOnly(audioRecord)
            _state.update { it.copy(error = "AudioRecord failed to initialize", phase = ConversePhase.PAUSED) }
            return
        }

        recorder = audioRecord
        micRunning = true
        try {
            audioRecord.startRecording()
        } catch (t: Throwable) {
            recordCrash(t, "ConverseSessionController.AudioRecord.startRecording")
            stopMic()
            _state.update { it.copy(error = t.message ?: "Could not start microphone", phase = ConversePhase.PAUSED) }
            return
        }

        micJob = scope.launch(Dispatchers.IO) { runMicLoop(audioRecord) }
    }

    private suspend fun runMicLoop(audioRecord: AudioRecord) {
        val shortWindow = ShortArray(WINDOW_SIZE)
        var speechDetectedInTurn = false
        var speechMsInTurn = 0L
        var silenceSinceSpeechMs = 0L
        var turnMs = 0L
        // Batch ~100ms of audio per VAD IPC call instead of one call per
        // 32ms window; keeps the loop responsive with small on-device models.
        val vadBuffer = ArrayList<Float>(WINDOW_SIZE * 4)
        var vadBufferMs = 0L
        try {
            while (micRunning && scope.isActive && active) {
                val read = audioRecord.read(shortWindow, 0, shortWindow.size)
                if (read == 0) { kotlinx.coroutines.yield(); continue }
                if (read < 0) throw LocalAiException("AudioRecord read failed: $read")

                val chunk = FloatArray(read) { i -> shortWindow[i] / 32768.0f }
                val chunkMs = (read * 1000L) / SAMPLE_RATE
                turnMs += chunkMs
                listeningMillisAccumulated += read * 1000.0 / SAMPLE_RATE
                _state.update { it.copy(listeningSeconds = (listeningMillisAccumulated / 1000.0).toInt()) }

                if (_state.value.muted) {
                    clearCurrentTurnSamples()
                    speechDetectedInTurn = false
                    speechMsInTurn = 0L
                    silenceSinceSpeechMs = 0L
                    turnMs = 0L
                    vadBuffer.clear()
                    vadBufferMs = 0L
                    continue
                }

                synchronized(currentTurnSamples) {
                    for (sample in chunk) currentTurnSamples.add(sample)
                    val excess = currentTurnSamples.size - MAX_TURN_SAMPLES
                    if (excess > 0) currentTurnSamples.subList(0, excess).clear()
                }

                val rms = SpeechInputDiagnostics.rms(chunk)
                val chunkHasSpeech = rms >= SPEECH_RMS_THRESHOLD
                if (chunkHasSpeech) {
                    speechDetectedInTurn = true
                    speechMsInTurn += chunkMs
                    silenceSinceSpeechMs = 0L
                } else if (speechDetectedInTurn) {
                    silenceSinceSpeechMs += chunkMs
                }

                for (sample in chunk) vadBuffer.add(sample)
                vadBufferMs += chunkMs
                val poppedSegments = if (vadBufferMs >= VAD_BATCH_MS) {
                    val batch = FloatArray(vadBuffer.size) { vadBuffer[it] }
                    vadBuffer.clear()
                    vadBufferMs = 0L
                    when (val result = runtime.acceptVadWaveform(batch)) {
                        is AiResult.Success -> result.value
                        is AiResult.Failure -> {
                            recordCrash(LocalAiException(result.message, result.cause), "ConverseSessionController.acceptVadWaveform")
                            // Don't hard-fail the turn on VAD hiccup; fall back to energy/silence commit.
                            emptyList()
                        }
                    }
                } else {
                    emptyList()
                }

                val shouldCommitByVad = poppedSegments.isNotEmpty()
                val shouldCommitBySilence = speechDetectedInTurn &&
                    speechMsInTurn >= MIN_SPEECH_BEFORE_SILENCE_COMMIT_MS &&
                    silenceSinceSpeechMs >= TRAILING_SILENCE_COMMIT_MS
                val shouldCommitByMaxDuration = speechDetectedInTurn && turnMs >= MAX_TURN_MS

                if (shouldCommitByVad || shouldCommitBySilence || shouldCommitByMaxDuration) {
                    val samples = when {
                        poppedSegments.isNotEmpty() -> poppedSegments.first()
                        else -> synchronized(currentTurnSamples) { currentTurnSamples.toFloatArray() }
                    }
                    micRunning = false
                    stopAudioRecordOnly(audioRecord)
                    clearCurrentTurnSamples()
                    if (recorder === audioRecord) recorder = null
                    micJob = null
                    if (samples.isEmpty()) {
                        startListening()
                    } else {
                        processSpeechSegment(samples)
                    }
                    break
                }
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            micRunning = false
            stopMic()
            if (recorder === audioRecord) recorder = null
            micJob = null
            recoverConversationFailure(t, "ConverseSessionController.runMicLoop")
        } finally {
            // Only release the record if this loop still owns it; a restarted
            // loop may already own a fresh AudioRecord.
            if (recorder === audioRecord) {
                micRunning = false
                stopAudioRecordOnly(audioRecord)
                recorder = null
            }
        }
    }

    private suspend fun processSpeechSegment(samples: FloatArray) {
        try {
            processSpeechSegmentInternal(samples)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recoverConversationFailure(t, "ConverseSessionController.processSpeechSegment")
        }
    }

    private suspend fun processSpeechSegmentInternal(samples: FloatArray) {
        if (!active || _state.value.phase == ConversePhase.PAUSED || _state.value.muted || samples.isEmpty()) {
            startListening()
            return
        }

        _state.update { it.copy(phase = ConversePhase.THINKING, currentTranscript = null, error = null) }
        val speakingSecondsAdded = ((samples.size.toDouble() / SAMPLE_RATE).toInt()).coerceAtLeast(1)
        _state.update { it.copy(speakingSeconds = it.speakingSeconds + speakingSecondsAdded) }

        val transcriptResult = runtime.transcribeSamples(samples, SAMPLE_RATE)
        val userTranscript = when (transcriptResult) {
            is AiResult.Success -> transcriptResult.value.trim()
            is AiResult.Failure -> {
                recordCrash(LocalAiException(transcriptResult.message, transcriptResult.cause), "ConverseSessionController.transcribeSamples")
                val hint = SpeechInputDiagnostics.failureMessage(transcriptResult.message)
                _state.update { it.copy(error = hint, phase = ConversePhase.LISTENING) }
                startListening()
                _state.update { it.copy(error = hint) }
                return
            }
        }

        if (userTranscript.isBlank()) {
            val hint = SpeechInputDiagnostics.emptyTranscriptMessage(samples)
            startListening()
            _state.update { it.copy(error = hint) }
            return
        }

        handleUserTranscript(userTranscript)
    }

    /**
     * Shared turn pipeline for mic ASR, phone dictation, and typed text:
     * tutor reply -> subtitles -> mistake log -> TTS playback -> listen again.
     */
    private suspend fun handleUserTranscript(userTranscript: String, fromText: Boolean = false) {
        if (!active || (!fromText && _state.value.phase == ConversePhase.PAUSED)) {
            startListening()
            return
        }
        if (turnInProgress) {
            // A turn is still being spoken; keep the mic alive instead of
            // leaving the UI in a stuck Thinking state.
            _state.update { it.copy(phase = ConversePhase.LISTENING, error = "Tutor is still replying. Wait a moment.") }
            startListening()
            return
        }
        turnInProgress = true
        try {
            _state.update { it.copy(phase = ConversePhase.THINKING, currentTranscript = userTranscript, error = null) }
            addSubtitle(TutorRole.USER, userTranscript)

            val knownWords = try { knownWordsProvider() } catch (t: CancellationException) { throw t } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.knownWordsProvider"); emptyList() }
            val focusWords = try { focusWordsProvider() } catch (t: CancellationException) { throw t } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.focusWordsProvider"); emptyList() }
            val scenario = _state.value.scenario
            val historySnapshot = _state.value.history.toList()
            val scenarioTurn = TutorTurn(
                TutorRole.MODEL,
                "Conversation scenario: ${scenario.title.take(60)}. ${scenario.promptHint.take(120)}".take(220)
            )
            val cappedTranscript = userTranscript.take(400)
            val cappedHistory = (listOf(scenarioTurn) + historySnapshot.takeLast(3)).map { it.copy(text = it.text.take(220)) }
            val replyResult = runtime.generateTutorReply(
                userTranscriptEs = cappedTranscript,
                knownWords = knownWords.take(24),
                focusWords = focusWords.take(4),
                history = cappedHistory
            )
            val reply = when (replyResult) {
                is AiResult.Success -> replyResult.value
                is AiResult.Failure -> {
                    recordCrash(LocalAiException(replyResult.message, replyResult.cause), "ConverseSessionController.generateTutorReply")
                    _state.update { it.copy(error = replyResult.message.ifBlank { "Local LLM tutor failed" }, phase = ConversePhase.LISTENING) }
                    startListening()
                    return
                }
            }

            val replySpanish = reply.replySpanish.trim()
            if (replySpanish.isEmpty()) {
                _state.update { it.copy(phase = ConversePhase.LISTENING, error = "Tutor returned an empty reply. Send your turn again.") }
                startListening()
                return
            }
            val updatedHistory = historySnapshot + listOf(
                TutorTurn(TutorRole.USER, userTranscript),
                TutorTurn(TutorRole.MODEL, replySpanish)
            )
            _state.update { it.copy(history = updatedHistory.takeLast(24), lastReplySpanish = replySpanish) }
            addSubtitle(
                role = TutorRole.MODEL,
                spanishText = replySpanish,
                englishGloss = reply.englishGloss,
                recastSpanish = reply.correctionSpanish,
                explanationShort = reply.explanationShort
            )

            val recorded = try {
                mistakeLogRepository.recordTutorMistake(
                    userSpokenText = userTranscript,
                    reply = reply,
                    sourceScreen = "Converse"
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recordCrash(t, "ConverseSessionController.recordTutorMistake")
                _state.update { it.copy(error = "Reply received; one mistake log could not be saved. Retry; diagnostics saved.") }
                null
            }
            if (recorded != null) _state.update { it.copy(mistakesLoggedThisCall = it.mistakesLoggedThisCall + 1) }

            _state.update { it.copy(phase = ConversePhase.SPEAKING) }
            speakReplyChunked(replySpanish, restartListening = active && !_state.value.muted)
        } finally {
            turnInProgress = false
        }
    }

    private suspend fun speakReplyChunked(replySpanish: String, restartListening: Boolean) {
        val chunks = SentenceChunker.splitSentenceChunks(replySpanish).ifEmpty { listOf(replySpanish.trim()) }.filter { it.isNotBlank() }
        if (chunks.isEmpty()) {
            _state.update { it.copy(phase = ConversePhase.LISTENING, error = "Tutor reply was empty. Tap to speak again.") }
            if (restartListening) startListening()
            return
        }

        tempDir.mkdirs()
        val renderedDir = File(tempDir, sessionId).apply { mkdirs() }
        val queue = Channel<File>(capacity = Channel.BUFFERED)

        val producer = scope.launch {
            try {
                chunks.forEachIndexed { index, chunk ->
                    val output = File(renderedDir, "reply_${System.currentTimeMillis()}_$index.wav")
                    // Timeout so a hung `:ai` render can never leave the call
                    // stuck in Speaking with no audio.
                    val synthResult = withTimeoutOrNull(30_000L) {
                        runtime.synthesizeSpeech(
                            chunk,
                            voiceId = appContext?.let { SpanishVoicePreferences.voiceId(it) } ?: "female",
                            outputWavFile = output
                        )
                    }
                    when (synthResult) {
                        is AiResult.Success -> queue.send(synthResult.value)
                        is AiResult.Failure -> {
                            recordCrash(LocalAiException(synthResult.message, synthResult.cause), "ConverseSessionController.synthesizeSpeech.chunk$index")
                            // Continue; direct TTS fallback below may still speak.
                        }
                        null -> recordCrash(LocalAiException("Speech synthesis timed out"), "ConverseSessionController.synthesizeSpeech.timeout$index")
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recordCrash(t, "ConverseSessionController.synthesizeSpeech.producer")
            } finally {
                queue.close()
            }
        }

        var playedAny = false
        try {
            for (audioFile in queue) {
                if (!active && !restartListening) break
                val ok = playAudioFileSuspending(audioFile)
                try { audioFile.delete() } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.deleteRenderedAudio") }
                if (ok) playedAny = true
                if (_state.value.phase != ConversePhase.SPEAKING) break
            }
        } catch (_: CancellationException) {
            throw CancellationException("Speech interrupted")
        } finally {
            producer.cancel()
            queue.close()
            try { renderedDir.deleteRecursively() } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.cleanupRenderedDir") }
        }

        // Guaranteed fallback: if file synthesis/playback produced no audible output,
        // speak directly with Android TextToSpeech (QUEUE_FLUSH).
        if (!playedAny && replySpanish.isNotBlank() && !closed.get()) {
            val directOk = speakWithAndroidTtsDirect(replySpanish)
            if (directOk) playedAny = true
        }

        if (!playedAny) {
            _state.update {
                it.copy(
                    error = "Reply ready, but audio playback failed. Tap Speak or try again.",
                    phase = ConversePhase.LISTENING
                )
            }
        } else {
            _state.update { it.copy(phase = ConversePhase.LISTENING, error = null) }
        }
        if (restartListening && active && !_state.value.muted && _state.value.phase != ConversePhase.PAUSED) startListening()
    }

    /**
     * Direct TextToSpeech fallback (QUEUE_FLUSH). Used only when file-based TTS fails.
     * Prefers the selected offline Spanish voice and applies natural pitch/rate.
     */
    private suspend fun speakWithAndroidTtsDirect(text: String): Boolean {
        val ctx = appContext ?: return false
        val spoken = SpanishTtsVoiceSelector.prepareNaturalSpanish(text)
        if (spoken.isBlank()) return false
        return withTimeoutOrNull(20_000L) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                var tts: TextToSpeech? = null
                val utteranceId = "converse_direct_${UUID.randomUUID()}"
                fun finish(ok: Boolean) {
                    if (!done.compareAndSet(false, true)) return
                    runCatching { tts?.stop() }
                    runCatching { tts?.shutdown() }
                    if (cont.isActive) cont.resume(ok)
                }
                try {
                    tts = TextToSpeech(ctx.applicationContext) { status ->
                        val engine = tts
                        if (status != TextToSpeech.SUCCESS || engine == null) {
                            finish(false); return@TextToSpeech
                        }
                        try {
                            SpanishTtsVoiceSelector.applyBestSpanishVoice(
                                engine = engine,
                                preferredVoiceName = SpanishVoicePreferences.androidVoiceName(ctx),
                                preferredGender = SpanishVoicePreferences.voiceId(ctx)
                            )
                            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit
                                override fun onDone(utteranceId: String?) { finish(true) }
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) { finish(false) }
                                override fun onError(utteranceId: String?, errorCode: Int) { finish(false) }
                            })
                            val params = Bundle()
                            val r = engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                            if (r != TextToSpeech.SUCCESS) finish(false)
                        } catch (_: Throwable) {
                            finish(false)
                        }
                    }
                } catch (_: Throwable) {
                    finish(false)
                }
                cont.invokeOnCancellation { runCatching { tts?.stop() }; runCatching { tts?.shutdown() } }
            }
        } ?: false
    }

    private suspend fun playAudioFileSuspending(file: File): Boolean {
        // Cap playback so a misbehaving MediaPlayer can't strand the call in Speaking.
        return withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine { continuation ->
                val finished = AtomicBoolean(false)
                fun complete(ok: Boolean) { if (finished.compareAndSet(false, true)) continuation.resume(ok) }
                audioPlayer.play(
                    filePath = file.absolutePath,
                    speed = 1.0f,
                    onCompletion = { complete(true) },
                    onError = { message ->
                        recordCrash(LocalAiException(message.ifBlank { "Audio playback failed" }), "ConverseSessionController.playAudioFileSuspending")
                        _state.update { it.copy(error = message.ifBlank { "Spanish audio playback failed; retry." }) }
                        complete(false)
                    }
                )
                continuation.invokeOnCancellation { audioPlayer.stop() }
            }
        } ?: false
    }

    private fun addSubtitle(
        role: TutorRole,
        spanishText: String,
        englishGloss: String? = null,
        recastSpanish: String? = null,
        explanationShort: String? = null
    ) {
        val id = ++subtitleId
        _state.update {
            it.copy(subtitles = (it.subtitles + ConverseSubtitle(id, role, spanishText, englishGloss, recastSpanish, explanationShort)).takeLast(80))
        }
    }

    private fun runtimeResetVad() {
        scope.launch {
            try {
                when (val result = runtime.resetVad()) {
                    is AiResult.Success -> Unit
                    is AiResult.Failure -> recordCrash(LocalAiException(result.message, result.cause), "ConverseSessionController.resetVad")
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recordCrash(t, "ConverseSessionController.resetVad")
            }
        }
    }

    private fun clearCurrentTurnSamples() = synchronized(currentTurnSamples) { currentTurnSamples.clear() }

    private fun stopAudioRecordOnly(audioRecord: AudioRecord) {
        try { audioRecord.stop() } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.AudioRecord.stop") }
        try { audioRecord.release() } catch (t: Throwable) { recordCrash(t, "ConverseSessionController.AudioRecord.release") }
    }

    private fun stopMic() {
        micRunning = false
        val audioRecord = recorder
        recorder = null
        if (audioRecord != null) stopAudioRecordOnly(audioRecord)
    }

    private fun stopEverything() {
        micRunning = false
        stopMic()
        audioPlayer.stop()
        micJob?.cancel()
        micJob = null
        clearCurrentTurnSamples()
        runtimeResetVad()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            active = false
            stopEverything()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val WINDOW_SIZE = 512
        private const val MAX_TURN_SAMPLES = SAMPLE_RATE * 8 // hard cap: 8s turn (keeps IPC small)
        private const val MAX_TURN_MS = 6_000L
        private const val TRAILING_SILENCE_COMMIT_MS = 900L
        private const val MIN_SPEECH_BEFORE_SILENCE_COMMIT_MS = 350L
        // Quiet phone-mic speech is common; keep this low so a soft answer
        // still auto-commits instead of leaving the UI stuck on Listening.
        private const val SPEECH_RMS_THRESHOLD = 0.004f
        private const val VAD_BATCH_MS = 100L
    }
}
