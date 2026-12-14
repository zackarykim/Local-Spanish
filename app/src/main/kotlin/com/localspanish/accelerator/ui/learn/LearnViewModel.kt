package com.localspanish.accelerator.ui.learn

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localspanish.accelerator.ui.safeCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.FsrsRating
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.data.repository.DailyMetricsRepository
import com.localspanish.accelerator.speech.SpeechInputDiagnostics
import com.localspanish.accelerator.data.repository.LessonItem
import com.localspanish.accelerator.data.repository.LessonRepository
import com.localspanish.accelerator.data.repository.LessonSession
import com.localspanish.accelerator.data.repository.MistakeLogRepository
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.domain.ai.LocalAiException
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.domain.ai.MicroResponseQuestionDto
import com.localspanish.accelerator.domain.ai.ModelMissingException
import com.localspanish.accelerator.domain.ai.TutorRole
import com.localspanish.accelerator.domain.ai.TutorTurn
import com.localspanish.accelerator.domain.audio.WavDuration
import com.localspanish.accelerator.domain.lesson.ClozeBuilder
import com.localspanish.accelerator.domain.lesson.ClozeChallenge
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import com.localspanish.accelerator.domain.lesson.ShadowingDiff
import com.localspanish.accelerator.domain.lesson.ShadowingResult
import com.localspanish.accelerator.domain.srs.FsrsScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WordProgressSummary(
    val wordId: Long = 0L,
    val spanish: String,
    val english: String,
    val previousState: FsrsState,
    val newState: FsrsState,
    val rating: FsrsRating? = null,
    val alreadyKnown: Boolean = false
)

data class SessionSummary(
    val sessionId: String,
    val itemsCompleted: Int,
    val wordsLeveledUp: List<WordProgressSummary>,
    val wordsMastered: Int,
    val listeningSeconds: Int,
    val speakingSeconds: Int,
    val mistakesLogged: Int,
    val elapsedSeconds: Int,
    val alreadyKnownCount: Int
)

data class ClozeResult(
    val submittedAnswer: String,
    val correctAnswer: String,
    val correct: Boolean,
    val fromSpeech: Boolean = false
)

data class MicroFeedback(
    val transcriptSpanish: String,
    val feedbackLineSpanish: String,
    val recastSpanish: String? = null,
    val explanationShort: String? = null,
    val englishGloss: String? = null
)

/** Which interactive exercise the current lesson item shows. */
enum class LearnExercise { LISTEN, SHADOW, CLOZE, TRANSLATE, SPEECH, CHAT }

/** One selectable Spanish reply in the "Complete the chat" exercise. */
data class ChatChoice(
    val spanish: String,
    val english: String,
    val correct: Boolean
)

data class LearnUiState(
    val loading: Boolean = true,
    val session: LessonSession? = null,
    val itemIndex: Int = 0,
    val revealSpanish: Boolean = false,
    val revealEnglish: Boolean = false,
    val slowMode: Boolean = false,
    val replayTick: Int = 0,
    val shadowingBusy: Boolean = false,
    val shadowingResult: ShadowingResult? = null,
    val shadowingError: String? = null,
    val clozeBusy: Boolean = false,
    val clozeResult: ClozeResult? = null,
    val microQuestion: String? = null,
    val microQuestionEnglishGloss: String? = null,
    val microQuestionBusy: Boolean = false,
    val microQuestionError: String? = null,
    val microBusy: Boolean = false,
    val microTranscript: String? = null,
    val microFeedback: MicroFeedback? = null,
    val microError: String? = null,
    val sessionCompleted: Boolean = false,
    val sessionSummary: SessionSummary? = null,
    val needsBuffer: Boolean = false,
    val audioError: String? = null,
    val error: String? = null,
    // Word-bank "Translate this sentence" exercise
    val translateBank: List<String> = emptyList(),
    val translatePlaced: List<Int> = emptyList(),
    val translateChecked: Boolean? = null,
    // "Complete the chat" exercise
    val chatIncoming: String = "",
    val chatChoices: List<ChatChoice> = emptyList(),
    val chatSelectedIndex: Int? = null,
    val chatPreparing: Boolean = false,
    val chatError: String? = null,
    val chatBookmarked: Boolean = false,
    val comboStreak: Int = 0
) {
    val currentItem: LessonItem?
        get() = session?.items?.getOrNull(itemIndex)

    val currentStage: LessonPlanner.LessonStage
        get() = LessonPlanner.stageForItemIndex(itemIndex)

    val currentItemNumber: Int get() = itemIndex + 1

    val playbackSpeed: Float
        get() = if (slowMode && currentStage == LessonPlanner.LessonStage.BLIND_LISTENING) 0.75f else 1.0f

    /**
     * Exercise style for the current item. The interactive styles are woven
     * through the main lesson: word-bank translation and a chat reply in the
     * cloze block, voice reply in the micro-response block.
     */
    val activeExercise: LearnExercise
        get() = when (currentStage) {
            LessonPlanner.LessonStage.BLIND_LISTENING -> LearnExercise.LISTEN
            LessonPlanner.LessonStage.SHADOWING -> LearnExercise.SHADOW
            LessonPlanner.LessonStage.CLOZE_RECALL -> when (itemIndex) {
                7 -> LearnExercise.TRANSLATE
                9 -> LearnExercise.CHAT
                else -> LearnExercise.CLOZE
            }
            LessonPlanner.LessonStage.MICRO_RESPONSE -> LearnExercise.SPEECH
        }
}

class LearnViewModel(
    private val lessonRepository: LessonRepository,
    private val runtime: LocalAiRuntime,
    private val scheduler: FsrsScheduler,
    private val wordDao: com.localspanish.accelerator.data.db.WordDao,
    private val sentenceCardDao: com.localspanish.accelerator.data.db.SentenceCardDao,
    private val mistakeLogRepository: MistakeLogRepository,
    private val dailyMetricsRepository: DailyMetricsRepository,
    private val onRequestBufferTopUp: () -> Unit = {},
    private val mistakeLogDao: com.localspanish.accelerator.data.db.MistakeLogDao? = null,
    private val appContext: Context? = null
) : ViewModel() {

    private val _state = MutableStateFlow(LearnUiState())
    val state: StateFlow<LearnUiState> = _state.asStateFlow()

    val errorMessage: String? get() = _state.value.error

    val coroutineExceptionHandler: CoroutineExceptionHandler = safeCoroutineExceptionHandler(
        context = appContext,
        tag = "LearnViewModel"
    ) { message ->
        _state.update { current ->
            current.copy(
                error = message,
                loading = false,
                shadowingBusy = false,
                shadowingError = message,
                clozeBusy = false,
                microBusy = false,
                microQuestionBusy = false
            )
        }
    }

    fun launch(block: suspend () -> Unit): Job = viewModelScope.launch(coroutineExceptionHandler) { block() }

    fun reportError(message: String) { _state.update { it.copy(error = message, loading = false) } }


    private var sessionStartedAtMs: Long = 0L
    private var sessionListeningSeconds: Int = 0
    private var sessionSpeakingSeconds: Int = 0
    private var sessionMistakesLogged: Int = 0
    private var sessionRatedCardIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private var sessionRatedWordIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private var sessionWordProgress = java.util.Collections.synchronizedList(mutableListOf<WordProgressSummary>())
    private var sessionWordsMastered = 0
    private var sessionAlreadyKnownCount = 0
    private var shownCardIdsThisSession = mutableSetOf<Long>()
    private var listeningCountedCardIdsThisPass = mutableSetOf<Long>()
    private var conversationHistory = mutableListOf<TutorTurn>()
    private val microQuestionCache = java.util.concurrent.ConcurrentHashMap<Long, MicroResponseQuestionDto>()
    private var microPrefetchJob: Job? = null
    private var microPrefetchStartedForSession = false
    /** Background-only scope: never depends on the Android main dispatcher. */
    private val microPrefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun startSession() {
        _state.update { it.copy(loading = true, error = null, audioError = null, sessionCompleted = false, sessionSummary = null, comboStreak = 0) }
        resetSessionAccumulators()
        val session = try {
            lessonRepository.loadNextSession()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "LearnViewModel.startSession")
            _state.update { it.copy(loading = false, error = t.message ?: "Could not load lesson") }
            requestBufferTopUpSafely("requestBufferTopUp.afterLoadFailure")
            return
        }

        if (session == null || session.items.size < LessonPlanner.ITEMS_PER_SESSION) {
            _state.update {
                it.copy(
                    loading = false,
                    session = null,
                    itemIndex = 0,
                    needsBuffer = true,
                    error = "No 12 matching sentence cards are ready. Check seeded starter lessons, then refresh; audio can still be synthesized on demand."
                )
            }
            requestBufferTopUpSafely("requestBufferTopUp.afterInsufficientCards")
            return
        }

        sessionStartedAtMs = System.currentTimeMillis()
        _state.update {
            it.copy(
                loading = false,
                session = session,
                itemIndex = 0,
                needsBuffer = false,
                error = null,
                sessionCompleted = false,
                sessionSummary = null
            ).withResetItem()
        }
    }

    suspend fun refresh() = startSession()

    fun toggleSlowMode() {
        _state.update { it.copy(slowMode = !it.slowMode, replayTick = it.replayTick + 1) }
    }

    fun replay() {
        _state.update { it.copy(replayTick = it.replayTick + 1) }
    }

    fun reportAudioError(message: String) {
        _state.update { it.copy(audioError = message.ifBlank { "Spanish audio playback failed" }) }
    }

    fun clearAudioError() = _state.update { it.copy(audioError = null) }

    fun revealSpanish() = _state.update { it.copy(revealSpanish = true) }
    fun revealEnglish() = _state.update { it.copy(revealEnglish = true) }

    fun markListeningForCurrentItem() {
        val item = _state.value.currentItem ?: return
        if (!listeningCountedCardIdsThisPass.add(item.card.id)) return
        sessionListeningSeconds += (WavDuration.durationMs(item.audioWavPath, item.spanishText) / 1000L).toInt().coerceAtLeast(1)
    }

    fun markSpeakingSeconds(samples: FloatArray, sampleRate: Int = 16000) {
        if (samples.isEmpty() || sampleRate <= 0) return
        sessionSpeakingSeconds += (samples.size.toDouble() / sampleRate.toDouble()).toInt().coerceAtLeast(1)
    }

    suspend fun rateCurrent(rating: FsrsRating) {
        val snapshot = _state.value
        if (snapshot.currentStage != LessonPlanner.LessonStage.BLIND_LISTENING || snapshot.currentItem == null) return
        val item = snapshot.currentItem ?: return
        val cardId = item.card.id
        if (!sessionRatedCardIds.add(cardId)) return

        val previous = item.targetWord
        val scheduled = try {
            scheduler.schedule(previous, rating, System.currentTimeMillis())
        } catch (t: CancellationException) {
            sessionRatedCardIds.remove(cardId); throw t
        } catch (t: Throwable) {
            sessionRatedCardIds.remove(cardId); recordCrash(t, "LearnViewModel.scheduler.schedule"); return
        }

        try {
            wordDao.update(scheduled)
        } catch (t: CancellationException) {
            sessionRatedCardIds.remove(cardId); throw t
        } catch (t: Throwable) {
            sessionRatedCardIds.remove(cardId)
            recordCrash(t, "LearnViewModel.wordDao.update")
            _state.update { it.copy(error = "Rating could not be saved; retry. Diagnostics saved.") }
            return
        }

        try { sentenceCardDao.markUsed(cardId) } catch (t: CancellationException) { throw t } catch (t: Throwable) {
            recordCrash(t, "LearnViewModel.sentenceCardDao.markUsed") // FSRS progress is already persisted; don't double-rate.
        }

        sessionRatedWordIds.add(item.idIfPresent(previous))
        sessionWordProgress.add(
            WordProgressSummary(
                wordId = previous.id,
                spanish = previous.spanish,
                english = previous.english,
                previousState = previous.fsrsState,
                newState = scheduled.fsrsState,
                rating = rating
            )
        )
        if (scheduled.fsrsState == FsrsState.MASTERED && previous.fsrsState != FsrsState.MASTERED) sessionWordsMastered += 1
        advance()
    }

    suspend fun markCurrentAlreadyKnown() {
        val snapshot = _state.value
        if (snapshot.currentStage != LessonPlanner.LessonStage.BLIND_LISTENING || snapshot.currentItem == null) return
        val item = snapshot.currentItem ?: return
        val cardId = item.card.id
        if (!sessionRatedCardIds.add(cardId)) return

        val previous = item.targetWord
        val scheduled = try {
            scheduler.markAlreadyKnown(previous, System.currentTimeMillis())
        } catch (t: CancellationException) {
            sessionRatedCardIds.remove(cardId); throw t
        } catch (t: Throwable) {
            sessionRatedCardIds.remove(cardId); recordCrash(t, "LearnViewModel.scheduler.markAlreadyKnown"); return
        }

        try {
            wordDao.update(scheduled)
        } catch (t: CancellationException) {
            sessionRatedCardIds.remove(cardId); throw t
        } catch (t: Throwable) {
            sessionRatedCardIds.remove(cardId)
            recordCrash(t, "LearnViewModel.wordDao.update.alreadyKnown")
            _state.update { it.copy(error = "Skip could not be saved; retry. Diagnostics saved.") }
            return
        }

        try { sentenceCardDao.markUsed(cardId) } catch (t: CancellationException) { throw t } catch (t: Throwable) {
            recordCrash(t, "LearnViewModel.sentenceCardDao.markUsed.alreadyKnown")
        }

        sessionRatedWordIds.add(item.targetWord.id)
        sessionAlreadyKnownCount += 1
        sessionWordProgress.add(
            WordProgressSummary(
                wordId = previous.id,
                spanish = previous.spanish,
                english = previous.english,
                previousState = previous.fsrsState,
                newState = scheduled.fsrsState,
                alreadyKnown = true
            )
        )
        if (previous.fsrsState != FsrsState.MASTERED) sessionWordsMastered += 1
        advance()
    }

    private fun LessonItem.idIfPresent(word: WordEntity): Long = word.id

    fun currentCloze(): ClozeChallenge {
        val snapshot = _state.value
        val item = snapshot.currentItem ?: return ClozeChallenge("", "", "", emptyList(), "", "none")
        val session = snapshot.session
        val pool = buildList {
            session?.knownWords?.forEach { add(it.spanish) }
            session?.focusWords?.forEach { add(it.spanish) }
            session?.items?.forEach { add(it.targetWord.spanish) }
        }.distinct()

        return ClozeBuilder.create(
            spanishText = item.spanishText,
            targetWordSpanish = item.targetWord.spanish,
            candidatePool = pool,
            seed = item.card.id.toInt() xor item.spanishText.hashCode()
        )
    }

    suspend fun submitShadowingSamples(samples: FloatArray, sampleRate: Int = 16000) {
        if (samples.isEmpty()) {
            _state.update { it.copy(shadowingError = "No speech was recorded. Try again.") }
            return
        }
        markSpeakingSeconds(samples, sampleRate)
        _state.update { it.copy(shadowingBusy = true, shadowingError = null, shadowingResult = null) }
        val transcriptResult = if (sampleRate == 16000) runtime.transcribeSamples(samples, sampleRate)
        else runtime.transcribeSamples(com.localspanish.accelerator.domain.ai.resampleTo16kMono(samples, sampleRate), 16000)
        when (transcriptResult) {
            is AiResult.Success -> {
                val transcript = transcriptResult.value.trim()
                if (transcript.isEmpty()) {
                    _state.update {
                        it.copy(
                            shadowingBusy = false,
                            shadowingError = SpeechInputDiagnostics.emptyTranscriptMessage(samples)
                        )
                    }
                } else {
                    submitShadowingTranscript(transcript)
                }
            }
            is AiResult.Failure -> _state.update {
                it.copy(
                    shadowingBusy = false,
                    shadowingError = SpeechInputDiagnostics.failureMessage(transcriptResult.message)
                )
            }
        }
    }

    fun submitShadowingTranscript(transcript: String) {
        val item = _state.value.currentItem ?: return
        val result = ShadowingDiff.diff(item.spanishText, transcript)
        _state.update { it.copy(shadowingBusy = false, shadowingResult = result, shadowingError = null) }
    }

    fun retryShadowing() = _state.update { it.copy(shadowingResult = null, shadowingError = null, replayTick = it.replayTick + 1) }

    fun reportSpeechError(message: String) {
        when (_state.value.currentStage) {
            LessonPlanner.LessonStage.SHADOWING -> _state.update { it.copy(shadowingBusy = false, shadowingError = message) }
            LessonPlanner.LessonStage.CLOZE_RECALL -> _state.update { it.copy(clozeBusy = false, error = message) }
            LessonPlanner.LessonStage.MICRO_RESPONSE -> _state.update { it.copy(microBusy = false, microError = message) }
            LessonPlanner.LessonStage.BLIND_LISTENING -> Unit
        }
    }

    suspend fun submitClozeOption(answer: String) = submitCloze(answer, fromSpeech = false)

    suspend fun submitClozeSpeech(samples: FloatArray, sampleRate: Int = 16000) {
        if (samples.isEmpty()) {
            _state.update { it.copy(error = "No speech was recorded. Try again.") }
            return
        }
        markSpeakingSeconds(samples, sampleRate)
        _state.update { it.copy(clozeBusy = true, error = null, clozeResult = null) }
        val transcriptResult = if (sampleRate == 16000) runtime.transcribeSamples(samples, sampleRate)
        else runtime.transcribeSamples(com.localspanish.accelerator.domain.ai.resampleTo16kMono(samples, sampleRate), 16000)
        when (transcriptResult) {
            is AiResult.Success -> {
                val transcript = transcriptResult.value.trim()
                if (transcript.isEmpty()) {
                    _state.update {
                        it.copy(
                            clozeBusy = false,
                            error = SpeechInputDiagnostics.emptyTranscriptMessage(samples)
                        )
                    }
                } else {
                    _state.update { it.copy(clozeBusy = false) }
                    submitCloze(transcript, fromSpeech = true)
                }
            }
            is AiResult.Failure -> _state.update {
                it.copy(
                    clozeBusy = false,
                    error = SpeechInputDiagnostics.failureMessage(transcriptResult.message)
                )
            }
        }
    }

    private suspend fun submitCloze(answer: String, fromSpeech: Boolean) {
        val challenge = currentCloze()
        if (challenge.answer.isBlank()) return
        val correct = challenge.isCorrect(answer)
        _state.update {
            it.copy(
                clozeResult = ClozeResult(
                    submittedAnswer = answer.trim(),
                    correctAnswer = challenge.answer,
                    correct = correct,
                    fromSpeech = fromSpeech
                ),
                error = null,
                comboStreak = if (correct) it.comboStreak + 1 else 0
            )
        }
    }

    // ── Word-bank "Translate this sentence" exercise ──────────────────────

    /** Builds the shuffled English word bank once per translate item. */
    fun prepareTranslateExercise() {
        val snapshot = _state.value
        if (snapshot.activeExercise != LearnExercise.TRANSLATE) return
        if (snapshot.translateBank.isNotEmpty()) return
        val item = snapshot.currentItem ?: return
        val correctTokens = item.englishText.split(Regex("\\s+")).map { it.trim() }.filter { it.isNotBlank() }
        if (correctTokens.isEmpty()) return
        val commonDistractors = listOf("the", "very", "always", "never", "with", "but", "today", "because")
        val distractors = commonDistractors
            .filter { candidate -> correctTokens.none { it.equals(candidate, ignoreCase = true) } }
            .take(3)
        val bank = (correctTokens + distractors).shuffled(java.util.Random(item.card.id * 31L + 7L))
        _state.update { it.copy(translateBank = bank) }
    }

    fun translatePlace(bankIndex: Int) {
        val snapshot = _state.value
        if (snapshot.translateChecked != null) return
        if (bankIndex !in snapshot.translateBank.indices) return
        if (bankIndex in snapshot.translatePlaced) return
        _state.update { it.copy(translatePlaced = it.translatePlaced + bankIndex) }
    }

    fun translateRemove(placedIndex: Int) {
        val snapshot = _state.value
        if (snapshot.translateChecked != null) return
        if (placedIndex !in snapshot.translatePlaced.indices) return
        _state.update { it.copy(translatePlaced = it.translatePlaced.filterIndexed { index, _ -> index != placedIndex }) }
    }

    fun translateCheck() {
        val snapshot = _state.value
        val item = snapshot.currentItem ?: return
        if (snapshot.translatePlaced.isEmpty()) return
        val assembled = snapshot.translatePlaced.mapNotNull { snapshot.translateBank.getOrNull(it) }.joinToString(" ")
        val correct = normalizeEnglish(assembled) == normalizeEnglish(item.englishText)
        _state.update {
            it.copy(
                translateChecked = correct,
                comboStreak = if (correct) it.comboStreak + 1 else 0
            )
        }
    }

    private fun normalizeEnglish(text: String): String = text.lowercase()
        .replace(Regex("[^a-z0-9áéíóúñü ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    // ── "Complete the chat" exercise ──────────────────────────────────────

    suspend fun prepareChatExercise() {
        val snapshot = _state.value
        if (snapshot.activeExercise != LearnExercise.CHAT) return
        if (snapshot.chatChoices.isNotEmpty() || snapshot.chatPreparing) return
        val item = snapshot.currentItem ?: return
        _state.update { it.copy(chatPreparing = true, chatError = null) }
        val question = snapshot.microQuestion?.takeIf { it.isNotBlank() } ?: item.spanishText
        val session = snapshot.session
        val replyResult = try {
            runtime.generateTutorReply(
                userTranscriptEs = question.take(400),
                knownWords = (session?.knownWords ?: emptyList()).take(24),
                focusWords = (listOfNotNull(item.targetWord) + (session?.focusWords ?: emptyList())).distinctBy { it.id }.take(4),
                history = emptyList()
            )
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "LearnViewModel.prepareChatExercise")
            AiResult.Failure(t.message ?: "Chat reply failed", t)
        }
        val correct = when (replyResult) {
            is AiResult.Success -> ChatChoice(
                spanish = replyResult.value.replySpanish.trim().ifBlank { item.spanishText },
                english = replyResult.value.englishGloss?.takeIf { it.isNotBlank() } ?: item.englishText,
                correct = true
            )
            is AiResult.Failure -> ChatChoice(item.spanishText, item.englishText, correct = true)
        }
        val otherItem = session?.items?.firstOrNull { it.card.id != item.card.id }
        var distractor = ChatChoice(
            spanish = otherItem?.spanishText ?: "No entiendo, lo siento.",
            english = otherItem?.englishText ?: "I don't understand, sorry.",
            correct = false
        )
        if (normalizeEnglish(distractor.spanish) == normalizeEnglish(correct.spanish)) {
            distractor = ChatChoice("No entiendo, lo siento.", "I don't understand, sorry.", false)
        }
        val choices = listOf(correct, distractor).shuffled(java.util.Random(item.card.id * 17L + 3L))
        _state.update {
            it.copy(
                chatIncoming = question,
                chatChoices = choices,
                chatPreparing = false,
                chatSelectedIndex = null,
                chatBookmarked = false
            )
        }
    }

    fun chatSelect(index: Int) {
        val snapshot = _state.value
        if (snapshot.chatSelectedIndex != null) return
        val choice = snapshot.chatChoices.getOrNull(index) ?: return
        _state.update {
            it.copy(
                chatSelectedIndex = index,
                comboStreak = if (choice.correct) it.comboStreak + 1 else 0
            )
        }
    }

    /** Bookmark the chosen phrase into a tiny local phrasebook. */
    fun bookmarkChatPhrase() {
        val snapshot = _state.value
        val choice = snapshot.chatSelectedIndex?.let { snapshot.chatChoices.getOrNull(it) } ?: return
        if (snapshot.chatBookmarked) return
        val prefs = appContext?.getSharedPreferences("learn_phrasebook", Context.MODE_PRIVATE)
        if (prefs != null) {
            val existing = prefs.getStringSet("phrases", emptySet()).orEmpty()
            prefs.edit().putStringSet("phrases", existing + "${choice.spanish}|${choice.english}").apply()
        }
        _state.update { it.copy(chatBookmarked = true) }
    }

    suspend fun submitMicroResponseSpeech(
        samples: FloatArray,
        sampleRate: Int = 16000,
        holdFeedbackForUi: Boolean = false
    ) {
        if (samples.isEmpty()) {
            _state.update { it.copy(microError = "No speech was recorded. Try again.") }
            return
        }
        markSpeakingSeconds(samples, sampleRate)
        _state.update { it.copy(microBusy = true, microError = null, microFeedback = null) }
        val transcriptResult = if (sampleRate == 16000) runtime.transcribeSamples(samples, sampleRate)
        else runtime.transcribeSamples(com.localspanish.accelerator.domain.ai.resampleTo16kMono(samples, sampleRate), 16000)
        when (transcriptResult) {
            is AiResult.Success -> {
                val transcript = transcriptResult.value.trim()
                if (transcript.isEmpty()) {
                    _state.update {
                        it.copy(
                            microBusy = false,
                            microError = SpeechInputDiagnostics.emptyTranscriptMessage(samples)
                        )
                    }
                } else {
                    processMicroResponse(transcript, holdFeedbackForUi)
                }
            }
            is AiResult.Failure -> _state.update {
                it.copy(
                    microBusy = false,
                    microError = SpeechInputDiagnostics.failureMessage(transcriptResult.message)
                )
            }
        }
    }

    suspend fun submitMicroResponseTranscript(transcript: String, holdFeedbackForUi: Boolean = false) =
        processMicroResponse(transcript.trim(), holdFeedbackForUi)

    private suspend fun processMicroResponse(transcriptSpanish: String, holdFeedbackForUi: Boolean = false) {
        if (transcriptSpanish.isBlank()) {
            _state.update { it.copy(microBusy = false, microError = "No Spanish speech recognized. Try again.") }
            return
        }

        val snapshot = _state.value
        val session = snapshot.session ?: return
        val focusWords = session.focusWords.take(4)
        val knownWords = session.knownWords.take(24)
        val question = snapshot.microQuestion.orEmpty().take(220)
        val cappedTranscript = transcriptSpanish.take(400)

        // Keep history tiny to guarantee Binder payload stays well under 64 KB.
        val recentHistory = (conversationHistory + listOf(
            TutorTurn(TutorRole.MODEL, question),
            TutorTurn(TutorRole.USER, cappedTranscript)
        )).takeLast(4).map { it.copy(text = it.text.take(220)) }

        val replyResult = runtime.generateTutorReply(
            userTranscriptEs = cappedTranscript,
            knownWords = knownWords,
            focusWords = focusWords,
            history = recentHistory
        )
        val reply = when (replyResult) {
            is AiResult.Success -> replyResult.value
            is AiResult.Failure -> {
                _state.update { it.copy(microBusy = false, microError = replyResult.message ?: "Local LLM micro-response failed") }
                return
            }
        }

        conversationHistory.add(TutorTurn(TutorRole.MODEL, question))
        conversationHistory.add(TutorTurn(TutorRole.USER, transcriptSpanish))
        conversationHistory.add(TutorTurn(TutorRole.MODEL, reply.replySpanish))

        val feedbackLine = reply.correctionSpanish
            ?.takeIf { it.isNotBlank() }
            ?: reply.replySpanish

        val feedback = MicroFeedback(
            transcriptSpanish = transcriptSpanish,
            feedbackLineSpanish = feedbackLine,
            recastSpanish = reply.correctionSpanish,
            explanationShort = reply.explanationShort,
            englishGloss = reply.englishGloss
        )
        _state.update { it.copy(microTranscript = transcriptSpanish, microFeedback = feedback, microBusy = false) }

        val recordedMistake = try {
            mistakeLogRepository.recordTutorMistake(
                userSpokenText = transcriptSpanish,
                reply = reply,
                sourceScreen = "Learn.Stage4"
            )
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // The conversation response itself is still valid; retain progress and report diagnostics.
            recordCrash(t, "LearnViewModel.recordTutorMistake")
            _state.update { it.copy(error = "Reply received; one mistake log could not be saved. Retry; diagnostics saved.") }
            null
        }
        if (recordedMistake != null) sessionMistakesLogged += 1

        if (holdFeedbackForUi) Unit else advance()
    }

    suspend fun prepareMicroQuestion() {
        val snapshot = _state.value
        if (snapshot.currentStage != LessonPlanner.LessonStage.MICRO_RESPONSE) return
        if (snapshot.microQuestion != null || snapshot.microQuestionBusy) return
        val session = snapshot.session ?: return

        val currentItem = snapshot.currentItem
        val cached = currentItem?.let { microQuestionCache[it.card.id] }
        if (cached != null) {
            _state.update {
                it.copy(
                    microQuestion = cached.questionSpanish,
                    microQuestionEnglishGloss = cached.englishGloss,
                    microQuestionBusy = false,
                    microQuestionError = null
                )
            }
            return
        }

        _state.update { it.copy(microQuestionBusy = true, microQuestionError = null) }
        val questionResult = runtime.generateMicroResponseQuestion(
            focusWords = (listOfNotNull(currentItem?.targetWord) + session.focusWords)
                .distinctBy { it.id }
                .take(4),
            knownWords = session.knownWords.take(24)
        )
        when (questionResult) {
            is AiResult.Success -> {
                currentItem?.let { microQuestionCache[it.card.id] = questionResult.value }
                _state.update {
                    it.copy(
                        microQuestion = questionResult.value.questionSpanish,
                        microQuestionEnglishGloss = questionResult.value.englishGloss,
                        microQuestionBusy = false
                    )
                }
            }
            is AiResult.Failure -> {
                _state.update { it.copy(microQuestionBusy = false, microQuestionError = questionResult.message ?: "Could not create micro-response question") }
            }
        }
    }

    /**
     * Warm the Stage 4 (items 11/12) micro-response questions while the learner
     * works through items 1-10. Results are cached by card id and shown
     * immediately when Stage 4 is reached.
     */
    private fun prefetchMicroQuestions(session: LessonSession) {
        if (microPrefetchStartedForSession) return
        microPrefetchStartedForSession = true
        microPrefetchJob?.cancel()
        microPrefetchJob = microPrefetchScope.launch(coroutineExceptionHandler) {
            // Let the learner settle into the middle of the session first; the
            // shared runtime then warms Stage 4 questions while items 3-10 run.
            delay(4_000L)
            for (index in 10 until LessonPlanner.ITEMS_PER_SESSION) {
                val item = session.items.getOrNull(index) ?: continue
                if (microQuestionCache.containsKey(item.card.id)) continue
                val result = runtime.generateMicroResponseQuestion(
                    focusWords = (listOf(item.targetWord) + session.focusWords)
                        .distinctBy { it.id }
                        .take(4),
                    knownWords = session.knownWords.take(24)
                )
                if (result is AiResult.Success) {
                    microQuestionCache[item.card.id] = result.value
                    val snapshot = _state.value
                    if (snapshot.currentItem?.card?.id == item.card.id &&
                        snapshot.currentStage == LessonPlanner.LessonStage.MICRO_RESPONSE &&
                        snapshot.microQuestion == null && !snapshot.microQuestionBusy
                    ) {
                        _state.update {
                            it.copy(
                                microQuestion = result.value.questionSpanish,
                                microQuestionEnglishGloss = result.value.englishGloss,
                                microQuestionError = null
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun advanceFromShadowingForUi() = advanceFromStageIfCurrent(LessonPlanner.LessonStage.SHADOWING)

    suspend fun advanceFromClozeForUi() = advanceFromStageIfCurrent(LessonPlanner.LessonStage.CLOZE_RECALL)

    suspend fun advanceFromMicroResponseForUi() = advanceFromStageIfCurrent(LessonPlanner.LessonStage.MICRO_RESPONSE)

    /** Advances from whatever exercise is currently shown (used by translate/chat). */
    suspend fun advanceFromCurrentExerciseForUi() = advanceFromStageIfCurrent(_state.value.currentStage)

    suspend fun retryMicroResponse() {
        _state.update {
            it.copy(
                microFeedback = null,
                microError = null,
                microTranscript = null,
                microBusy = false,
                microQuestion = null,
                microQuestionEnglishGloss = null,
                microQuestionBusy = false,
                microQuestionError = null,
                chatIncoming = "",
                chatChoices = emptyList(),
                chatSelectedIndex = null,
                chatPreparing = false,
                chatError = null,
                chatBookmarked = false
            )
        }
        if (_state.value.currentStage == LessonPlanner.LessonStage.MICRO_RESPONSE) prepareMicroQuestion()
        if (_state.value.activeExercise == LearnExercise.CHAT) {
            viewModelScope.launch(coroutineExceptionHandler) { prepareChatExercise() }
        }
    }

    fun returnToUnitPath() {
        _state.update {
            it.copy(
                session = null,
                itemIndex = 0,
                sessionCompleted = false,
                sessionSummary = null,
                loading = false,
                error = null
            ).withResetItem()
        }
    }

    private val progressionMutex = kotlinx.coroutines.sync.Mutex()

    private suspend fun advanceFromStageIfCurrent(stage: LessonPlanner.LessonStage) =
        progressionMutex.withLock {
            val snapshot = _state.value
            if (!snapshot.sessionCompleted && snapshot.currentStage == stage) advanceUnlocked()
        }

    private suspend fun advance() = progressionMutex.withLock { advanceUnlocked() }

    private suspend fun advanceUnlocked() {
        val snapshot = _state.value
        if (snapshot.sessionCompleted) return
        if (snapshot.itemIndex >= LessonPlanner.ITEMS_PER_SESSION - 1) {
            finishSession()
        } else {
            _state.update { it.copy(itemIndex = it.itemIndex + 1).withResetItem() }
            listeningCountedCardIdsThisPass.clear()
            if (_state.value.itemIndex >= 2) {
                _state.value.session?.let { prefetchMicroQuestions(it) }
            }
            if (_state.value.currentStage == LessonPlanner.LessonStage.MICRO_RESPONSE) prepareMicroQuestion()
            prepareTranslateExercise()
            if (_state.value.activeExercise == LearnExercise.CHAT) {
                viewModelScope.launch(coroutineExceptionHandler) { prepareChatExercise() }
            }
        }
    }

    private suspend fun finishSession() {
        val sessionId = _state.value.session?.id.orEmpty()
        // A completed lesson is a real learning milestone: words the learner
        // rated Good/Easy across the full 12-item session graduate to MASTERED
        // immediately so unit rows and the top X/1000 counter move right away.
        promoteCompletedLessonToMastery()
        val elapsedSeconds = ((System.currentTimeMillis() - sessionStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
        val summary = SessionSummary(
            sessionId = sessionId,
            itemsCompleted = LessonPlanner.ITEMS_PER_SESSION,
            wordsLeveledUp = synchronized(sessionWordProgress) { sessionWordProgress.toList() },
            wordsMastered = sessionWordsMastered,
            listeningSeconds = sessionListeningSeconds,
            speakingSeconds = sessionSpeakingSeconds,
            mistakesLogged = sessionMistakesLogged,
            elapsedSeconds = elapsedSeconds,
            alreadyKnownCount = sessionAlreadyKnownCount
        )

        persistProgress("recordSessionCompleted") { dailyMetricsRepository.recordSessionCompleted(wordsMastered = sessionWordsMastered) }
        persistProgress("addListeningSeconds") { dailyMetricsRepository.addListeningSeconds(sessionListeningSeconds) }
        persistProgress("addSpeakingSeconds") { dailyMetricsRepository.addSpeakingSeconds(sessionSpeakingSeconds) }
        persistProgress("onRequestBufferTopUp") { onRequestBufferTopUp() }

        _state.update { it.copy(sessionCompleted = true, sessionSummary = summary, microBusy = false) }
    }

    /**
     * Promotes the words the learner answered correctly (Good/Easy) during a
     * fully completed lesson from REVIEW to MASTERED. Their FSRS stability and
     * due date are preserved, so reviews still happen on schedule; only the
     * user-visible mastery counter changes. A later Again rating can demote a
     * mastered word, which keeps the metric honest.
     */
    private suspend fun promoteCompletedLessonToMastery() {
        val snapshot = synchronized(sessionWordProgress) { sessionWordProgress.toList() }
        if (snapshot.isEmpty()) return
        val promoted = mutableSetOf<Long>()
        for (entry in snapshot) {
            if (entry.alreadyKnown) continue
            val rating = entry.rating ?: continue
            if (rating != FsrsRating.GOOD && rating != FsrsRating.EASY) continue
            if (entry.newState == FsrsState.MASTERED) continue
            if (entry.wordId <= 0L) continue
            val changed = try {
                wordDao.updateState(entry.wordId, FsrsState.MASTERED)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                recordCrash(t, "LearnViewModel.promoteMastery.updateState")
                0
            }
            if (changed > 0) promoted.add(entry.wordId)
        }
        if (promoted.isEmpty()) return
        synchronized(sessionWordProgress) {
            for (i in sessionWordProgress.indices) {
                val entry = sessionWordProgress[i]
                if (entry.wordId in promoted) {
                    sessionWordProgress[i] = entry.copy(newState = FsrsState.MASTERED)
                }
            }
        }
        sessionWordsMastered += promoted.size
    }

    private fun requestBufferTopUpSafely(tag: String) {
        try { onRequestBufferTopUp() } catch (t: CancellationException) { throw t } catch (t: Throwable) { recordCrash(t, tag) }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        val context = appContext
        try {
            if (context != null) CrashLog.init(context).record(throwable, tag)
            else CrashLog.get()?.record(throwable, tag)
        } catch (_: Throwable) {
            // Crash diagnostics are best-effort and must not replace the original failure.
        }
    }

    private suspend fun persistProgress(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "LearnViewModel.$label")
            _state.update { it.copy(error = "Lesson completed; one progress update needs retry. Diagnostics saved.") }
        }
    }

    private fun LearnUiState.withResetItem(): LearnUiState = copy(
        revealSpanish = false,
        revealEnglish = false,
        audioError = null,
        shadowingBusy = false,
        shadowingResult = null,
        shadowingError = null,
        clozeBusy = false,
        clozeResult = null,
        microQuestion = null,
        microQuestionEnglishGloss = null,
        microQuestionBusy = false,
        microQuestionError = null,
        microBusy = false,
        microTranscript = null,
        microFeedback = null,
        microError = null,
        translateBank = emptyList(),
        translatePlaced = emptyList(),
        translateChecked = null,
        chatIncoming = "",
        chatChoices = emptyList(),
        chatSelectedIndex = null,
        chatPreparing = false,
        chatError = null,
        chatBookmarked = false
    )

    private fun resetSessionAccumulators() {
        microPrefetchJob?.cancel()
        microPrefetchJob = null
        microPrefetchStartedForSession = false
        microQuestionCache.clear()
        sessionStartedAtMs = 0L
        sessionListeningSeconds = 0
        sessionSpeakingSeconds = 0
        sessionMistakesLogged = 0
        sessionRatedCardIds = java.util.concurrent.ConcurrentHashMap.newKeySet()
        sessionRatedWordIds = java.util.concurrent.ConcurrentHashMap.newKeySet()
        sessionWordProgress = java.util.Collections.synchronizedList(mutableListOf())
        sessionWordsMastered = 0
        sessionAlreadyKnownCount = 0
        shownCardIdsThisSession = mutableSetOf()
        listeningCountedCardIdsThisPass = mutableSetOf()
        conversationHistory = mutableListOf()
    }

    // Supplied for callers that want to persist extra phrasing issues discovered in shadowing/cloze.
    suspend fun logExtraMistake(userSpokenText: String, correctedSpanishText: String, explanationShort: String, sourceScreen: String): Long? {
        val id = mistakeLogRepository.recordMistake(userSpokenText, correctedSpanishText, explanationShort, sourceScreen)
        sessionMistakesLogged += 1
        return id
    }

    // Read-only convenience for tests / future mistake review; uses optional injected DAO when supplied.
    suspend fun recentMistakes(count: Int = 50): List<MistakeLogEntity> =
        mistakeLogDao?.getRecent(count) ?: mistakeLogRepository.recent(count)

    override fun onCleared() {
        microPrefetchJob?.cancel()
        microPrefetchScope.cancel()
        super.onCleared()
    }
}

class LearnViewModelFactory(
    private val appDatabase: AppDatabase,
    private val runtime: LocalAiRuntime,
    private val onRequestBufferTopUp: () -> Unit,
    private val appContext: Context? = null
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(LearnViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return LearnViewModel(
                lessonRepository = LessonRepository(appDatabase),
                runtime = runtime,
                scheduler = FsrsScheduler(),
                wordDao = appDatabase.wordDao(),
                sentenceCardDao = appDatabase.sentenceCardDao(),
                mistakeLogRepository = MistakeLogRepository(appDatabase.mistakeLogDao()),
                dailyMetricsRepository = DailyMetricsRepository(appDatabase.dailyMetricsDao()),
                onRequestBufferTopUp = onRequestBufferTopUp,
                mistakeLogDao = appDatabase.mistakeLogDao(),
                appContext = appContext?.applicationContext
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class ${modelClass.name}")
    }
}
