package com.localspanish.accelerator.ui.learn

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.data.db.FsrsRating
import com.localspanish.accelerator.data.repository.LessonItem
import com.localspanish.accelerator.data.repository.LessonPlanItem
import com.localspanish.accelerator.data.repository.LessonRepository
import com.localspanish.accelerator.data.seed.LexiconSeeder
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.lesson.ClozeChallenge
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import com.localspanish.accelerator.domain.lesson.ShadowingWordStatus
import com.localspanish.accelerator.speech.HoldToSpeakButton
import com.localspanish.accelerator.speech.SentenceAudioPlayer
import com.localspanish.accelerator.speech.SpanishVoicePreferences
import com.localspanish.accelerator.ui.theme.AccentPrimary
import com.localspanish.accelerator.ui.theme.AccentPrimaryLip
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.AccentSecondaryLip
import com.localspanish.accelerator.ui.theme.BottomLip
import com.localspanish.accelerator.ui.theme.CanvasBackground
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.DangerRedLip
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OutlineStrong
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SuccessEmerald
import com.localspanish.accelerator.ui.theme.SuccessEmeraldLip
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.ui.theme.TactileCard
import com.localspanish.accelerator.ui.theme.TextPrimary
import com.localspanish.accelerator.ui.theme.TextSecondary
import com.localspanish.accelerator.work.PodcastAutoScheduler
import com.localspanish.accelerator.work.SentenceBufferScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun LearnScreen(onOpenMistakes: () -> Unit = {}, onOpenSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as SpanishAcceleratorApp
    var lessonRequested by remember { mutableStateOf(false) }
    var lessonPlan by remember { mutableStateOf<List<LessonPlanItem>>(emptyList()) }
    val lessonRepository = remember { LessonRepository(app.container.database) }
    val viewModel: LearnViewModel = viewModel(
        factory = LearnViewModelFactory(
            appDatabase = app.container.database,
            runtime = app.container.localAiRuntime,
            onRequestBufferTopUp = {
                SentenceBufferScheduler.enqueueOneShot(app)
                PodcastAutoScheduler.enqueueOneShot(app)
            },
            appContext = app.applicationContext
        )
    )
    val state by viewModel.state.collectAsState()

    // Phone dictation fallback: lets the user speak using the system recognizer
    // when the bundled ASR model is missing or unhappy.
    val speechRecognizerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        val transcript = matches.firstOrNull()?.trim().orEmpty()
        if (transcript.isBlank()) {
            viewModel.reportSpeechError("Phone dictation returned no words. Try again, or type the answer.")
            return@rememberLauncherForActivityResult
        }
        when (state.currentStage) {
            LessonPlanner.LessonStage.SHADOWING -> viewModel.submitShadowingTranscript(transcript)
            LessonPlanner.LessonStage.CLOZE_RECALL -> viewModel.launch { viewModel.submitClozeOption(transcript) }
            LessonPlanner.LessonStage.MICRO_RESPONSE -> viewModel.launch { viewModel.submitMicroResponseTranscript(transcript) }
            LessonPlanner.LessonStage.BLIND_LISTENING -> Unit
        }
    }

    LaunchedEffect(lessonRequested, state.itemIndex, state.sessionCompleted, state.sessionSummary?.sessionId) {
        try {
            lessonPlan = lessonRepository.loadLessonPlan()
        } catch (t: CancellationException) {
            throw t
        } catch (_: Throwable) {
            // Keep the last valid path; lesson loading itself reports errors.
        }
    }

    val audioPlayer = remember {
        SentenceAudioPlayer(
            appContext = app.applicationContext,
            synthesizeSpeech = { spokenText, outputWavFile ->
                val rendered = app.container.localAiRuntime.synthesizeSpeech(
                    text = spokenText,
                    voiceId = SpanishVoicePreferences.voiceId(app),
                    outputWavFile = outputWavFile
                )
                rendered is AiResult.Success && rendered.value.isFile && rendered.value.length() > 0L
            }
        )
    }

    var microphoneGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneGranted = granted
        val action = pendingMicAction
        pendingMicAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.reportSpeechError("Microphone permission denied. Enable it in Settings to use dictation or speak.")
        }
    }
    // Launch system dictation, requesting RECORD_AUDIO first if needed.
    val phoneDictation: () -> Unit = {
        val launchDictation: () -> Unit = {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-MX")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla en español")
            }
            val resolver = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            if (resolver == null) {
                viewModel.reportSpeechError("Phone dictation is not available on this device. Type the answer instead.")
            } else {
                runCatching { speechRecognizerLauncher.launch(intent) }
                    .onFailure { viewModel.reportSpeechError("Phone dictation could not open. Type the answer instead.") }
            }
        }
        if (microphoneGranted) launchDictation() else {
            pendingMicAction = launchDictation
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) audioPlayer.stop()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            audioPlayer.close()
        }
    }

    val item = state.currentItem
    val itemCardId = item?.card?.id
    val replayTick = state.replayTick
    val playbackSpeed = state.playbackSpeed

    // If the bundled on-device recognizer fails, fall back once per item to the
    // system dictation dialog (which works on this device) so voice input never
    // dead-ends. Only speech-related errors trigger this.
    var autoDictationKey by remember { mutableStateOf<String?>(null) }
    val speechIssue = state.shadowingError
        ?: state.microError
        ?: state.error?.takeIf { message ->
            listOf("recogniz", "speech", "microphone", "dictation", "model").any { message.contains(it, ignoreCase = true) }
        }
    LaunchedEffect(speechIssue, itemCardId) {
        val issue = speechIssue ?: return@LaunchedEffect
        val card = itemCardId ?: return@LaunchedEffect
        val key = "$card|$issue"
        if (autoDictationKey == key) return@LaunchedEffect
        autoDictationKey = key
        phoneDictation()
    }

    LaunchedEffect(itemCardId, replayTick, playbackSpeed, state.sessionCompleted) {
        if (item != null && !state.sessionCompleted) {
            audioPlayer.stop()
            viewModel.launch { viewModel.markListeningForCurrentItem() }
            viewModel.clearAudioError()
            audioPlayer.play(
                filePath = item.audioWavPath,
                speed = playbackSpeed,
                spokenText = item.spanishText,
                onCompletion = { viewModel.revealSpanish() },
                onError = { message ->
                    viewModel.reportAudioError(message)
                    // If audio failed, still show the Spanish so the lesson is not blind.
                    viewModel.revealSpanish()
                }
            )
        } else {
            audioPlayer.stop()
        }
    }

    // Safety: (re)prepare the interactive exercise state if it is missing
    // (e.g. after process recreation or entering an item another way).
    LaunchedEffect(state.itemIndex, state.activeExercise) {
        when (state.activeExercise) {
            LearnExercise.TRANSLATE -> viewModel.prepareTranslateExercise()
            LearnExercise.CHAT -> {
                if (state.chatChoices.isEmpty() && !state.chatPreparing) {
                    viewModel.launch { viewModel.prepareChatExercise() }
                }
            }
            else -> Unit
        }
    }

    // Every branch renders visible content: the unit path, a loading card, a
    // retry/fallback card, the active lesson, or the celebration screen. The
    // center area can never be blank while the HUD and bottom nav are visible.
    when {
        state.sessionCompleted -> LessonCelebration(
            onStartAnother = { viewModel.launch { startLesson(app, lessonRepository, viewModel) } },
            onOpenMistakes = onOpenMistakes,
            onReturnToPath = {
                viewModel.returnToUnitPath()
                lessonRequested = false
            },
            summary = state.sessionSummary
        )

        !lessonRequested && state.session == null -> LessonUnitPath(
            onStartLesson = {
                lessonRequested = true
                viewModel.launch { startLesson(app, lessonRepository, viewModel) }
            },
            lessonPlan = lessonPlan
        )

        state.loading || state.session == null || item == null -> LearnStatusCard(
            title = if (state.loading) "Preparing your lesson…" else "Lesson not ready yet",
            message = state.error
                ?: "Building a 12-item offline lesson from your saved sentences. This usually takes a few seconds.",
            busy = state.loading,
            onRefresh = { viewModel.launch { viewModel.refresh() } },
            onBackToPath = {
                lessonRequested = false
                viewModel.returnToUnitPath()
            },
            onOpenSettings = onOpenSettings
        )

        else -> LessonContent(
            state = state,
            item = item,
            microphoneGranted = microphoneGranted,
            onPermissionRequired = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onPhoneDictation = phoneDictation,
            onOpenSettings = onOpenSettings,
            onReplay = viewModel::replay,
            onToggleSlowMode = viewModel::toggleSlowMode,
            onRevealSpanish = viewModel::revealSpanish,
            onRevealEnglish = viewModel::revealEnglish,
            onRate = { rating -> viewModel.launch { viewModel.rateCurrent(rating) } },
            onAlreadyKnown = { viewModel.launch { viewModel.markCurrentAlreadyKnown() } },
            onShadowingSamples = { samples ->
                audioPlayer.stop()
                viewModel.launch { viewModel.submitShadowingSamples(samples) }
            },
            onShadowingRetry = viewModel::retryShadowing,
            onShadowingContinue = { viewModel.launch { viewModel.advanceFromShadowingForUi() } },
            onClozeOption = { answer -> viewModel.launch { viewModel.submitClozeOption(answer) } },
            onClozeSpeech = { samples ->
                audioPlayer.stop()
                viewModel.launch { viewModel.submitClozeSpeech(samples) }
            },
            onClozeContinue = { viewModel.launch { viewModel.advanceFromClozeForUi() } },
            onMicroSamples = { samples ->
                audioPlayer.stop()
                viewModel.launch { viewModel.submitMicroResponseSpeech(samples, holdFeedbackForUi = true) }
            },
            onMicroContinue = { viewModel.launch { viewModel.advanceFromMicroResponseForUi() } },
            onMicroRetry = { viewModel.launch { viewModel.retryMicroResponse() } },
            onSpeechError = viewModel::reportSpeechError,
            onTranslatePlace = viewModel::translatePlace,
            onTranslateRemove = viewModel::translateRemove,
            onTranslateCheck = viewModel::translateCheck,
            onTranslateContinue = { viewModel.launch { viewModel.advanceFromCurrentExerciseForUi() } },
            onChatSelect = viewModel::chatSelect,
            onChatBookmark = viewModel::bookmarkChatPhrase,
            onChatContinue = { viewModel.launch { viewModel.advanceFromCurrentExerciseForUi() } },
            onSpeak = { text ->
                if (text.isNotBlank()) {
                    audioPlayer.stop()
                    audioPlayer.play(filePath = "", spokenText = text)
                }
            },
            clozeChallenge = viewModel.currentCloze()
        )
    }
}

private suspend fun startLesson(
    app: SpanishAcceleratorApp,
    lessonRepository: LessonRepository,
    viewModel: LearnViewModel
) {
    try {
        if (lessonRepository.loadLessonPlan().isEmpty()) {
            LexiconSeeder.seedIfEmpty(app.applicationContext, app.container.database)
        }
    } catch (t: CancellationException) {
        throw t
    } catch (_: Throwable) {
        // startSession still has seeded/starter recovery.
    }
    viewModel.startSession()
}

// ───────────────────────────── Status cards ─────────────────────────────

@Composable
private fun LearnStatusCard(
    title: String,
    message: String,
    busy: Boolean,
    onRefresh: () -> Unit,
    onBackToPath: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        TactileCard(accent = AccentSecondary, modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (busy) {
                    CircularProgressIndicator(color = AccentSecondary, modifier = Modifier.size(34.dp))
                } else {
                    Text("⚠️", fontSize = 30.sp)
                }
                Text(
                    title,
                    color = TextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    message,
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
                if (!busy) {
                    TactileButton(
                        onClick = onRefresh,
                        accent = AccentSecondary,
                        accentLip = AccentSecondaryLip,
                        contentColor = CanvasBackground
                    ) { Text("Retry lesson", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                        Text("Open Settings")
                    }
                }
                TextButton(onClick = onBackToPath) { Text("Back to unit path", color = TextSecondary) }
            }
        }
    }
}

// ───────────────────────────── Lesson body ─────────────────────────────

@Composable
private fun LessonContent(
    state: LearnUiState,
    item: LessonItem,
    microphoneGranted: Boolean,
    onPermissionRequired: () -> Unit,
    onPhoneDictation: () -> Unit,
    onOpenSettings: () -> Unit,
    onReplay: () -> Unit,
    onToggleSlowMode: () -> Unit,
    onRevealSpanish: () -> Unit,
    onRevealEnglish: () -> Unit,
    onRate: (FsrsRating) -> Unit,
    onAlreadyKnown: () -> Unit,
    onShadowingSamples: (FloatArray) -> Unit,
    onShadowingRetry: () -> Unit,
    onShadowingContinue: () -> Unit,
    onClozeOption: (String) -> Unit,
    onClozeSpeech: (FloatArray) -> Unit,
    onClozeContinue: () -> Unit,
    onMicroSamples: (FloatArray) -> Unit,
    onMicroContinue: () -> Unit,
    onMicroRetry: () -> Unit,
    onSpeechError: (String) -> Unit,
    onTranslatePlace: (Int) -> Unit,
    onTranslateRemove: (Int) -> Unit,
    onTranslateCheck: () -> Unit,
    onTranslateContinue: () -> Unit,
    onChatSelect: (Int) -> Unit,
    onChatBookmark: () -> Unit,
    onChatContinue: () -> Unit,
    onSpeak: (String) -> Unit,
    clozeChallenge: ClozeChallenge
) {
    Column(Modifier.fillMaxSize()) {
        LessonHud(state)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val showSpotlight = state.activeExercise != LearnExercise.TRANSLATE && state.activeExercise != LearnExercise.CHAT
            if (showSpotlight) {
                ItemCard(
                    state = state,
                    item = item,
                    onReplay = onReplay,
                    onToggleSlowMode = onToggleSlowMode,
                    onRevealSpanish = onRevealSpanish,
                    onRevealEnglish = onRevealEnglish
                )
            }

            when (state.activeExercise) {
                LearnExercise.LISTEN -> BlindListeningPanel(
                    state = state,
                    onRate = onRate,
                    onAlreadyKnown = onAlreadyKnown
                )
                LearnExercise.SHADOW -> ShadowingPanel(
                    state = state,
                    microphoneGranted = microphoneGranted,
                    onPermissionRequired = onPermissionRequired,
                    onSamples = onShadowingSamples,
                    onRetry = onShadowingRetry,
                    onContinue = onShadowingContinue,
                    onPhoneDictation = onPhoneDictation,
                    onError = onSpeechError
                )
                LearnExercise.CLOZE -> ClozePanel(
                    state = state,
                    challenge = clozeChallenge,
                    microphoneGranted = microphoneGranted,
                    onPermissionRequired = onPermissionRequired,
                    onOption = onClozeOption,
                    onSpeech = onClozeSpeech,
                    onContinue = onClozeContinue,
                    onPhoneDictation = onPhoneDictation,
                    onError = onSpeechError
                )
                LearnExercise.TRANSLATE -> TranslateExercise(
                    state = state,
                    item = item,
                    onPlace = onTranslatePlace,
                    onRemove = onTranslateRemove,
                    onCheck = onTranslateCheck,
                    onContinue = onTranslateContinue,
                    onSpeak = onSpeak
                )
                LearnExercise.SPEECH -> MicroResponsePanel(
                    state = state,
                    microphoneGranted = microphoneGranted,
                    onPermissionRequired = onPermissionRequired,
                    onSamples = onMicroSamples,
                    onContinue = onMicroContinue,
                    onRetry = onMicroRetry,
                    onPhoneDictation = onPhoneDictation,
                    onError = onSpeechError
                )
                LearnExercise.CHAT -> ChatExercise(
                    state = state,
                    item = item,
                    onSelect = onChatSelect,
                    onBookmark = onChatBookmark,
                    onContinue = onChatContinue,
                    onSpeak = onSpeak,
                    onRetry = onMicroRetry
                )
            }

            ErrorBanner(state = state, onOpenSettings = onOpenSettings)
        }
    }
}

@Composable
private fun LessonHud(state: LearnUiState) {
    val stageLabel = when (state.activeExercise) {
        LearnExercise.LISTEN -> "Listen"
        LearnExercise.SHADOW -> "Speak"
        LearnExercise.CLOZE -> "Fill the blank"
        LearnExercise.TRANSLATE -> "Translate"
        LearnExercise.SPEECH -> "Real reply"
        LearnExercise.CHAT -> "Chat reply"
    }
    val itemNumber = state.currentItemNumber.coerceIn(1, LessonPlanner.ITEMS_PER_SESSION)
    val progress = itemNumber.toFloat() / LessonPlanner.ITEMS_PER_SESSION.toFloat()

    Surface(color = SurfaceContainerLow, shadowElevation = 4.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "$itemNumber / ${LessonPlanner.ITEMS_PER_SESSION} · $stageLabel",
                    color = TextPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                if (state.comboStreak >= 2) {
                    Surface(color = AccentPrimary.copy(alpha = 0.18f), shape = RoundedCornerShape(999.dp), border = BorderStroke(1.dp, AccentPrimary)) {
                        Text(
                            "COMBO x${state.comboStreak}",
                            color = AccentPrimary,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                        )
                    }
                } else {
                    Text("Lesson", color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
            }
            Box(Modifier.fillMaxWidth().height(8.dp).background(BottomLip, RoundedCornerShape(999.dp))) {
                Box(Modifier.fillMaxWidth(progress).height(8.dp).background(SuccessEmerald, RoundedCornerShape(999.dp)))
            }
        }
    }
}

@Composable
private fun ItemCard(
    state: LearnUiState,
    item: LessonItem,
    onReplay: () -> Unit,
    onToggleSlowMode: () -> Unit,
    onRevealSpanish: () -> Unit,
    onRevealEnglish: () -> Unit
) {
    val blind = state.currentStage == LessonPlanner.LessonStage.BLIND_LISTENING
    // Fill-the-blank must not show the full Spanish above the options: that
    // would give away the answer.
    val hideSpanish = state.currentStage == LessonPlanner.LessonStage.CLOZE_RECALL
    val showSpanish = !hideSpanish && (!blind || state.revealSpanish)
    val showEnglish = !blind || state.revealEnglish

    TactileCard(accent = AccentSecondary, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!hideSpanish) {
                    Surface(color = AccentPrimary.copy(alpha = 0.16f), shape = RoundedCornerShape(999.dp)) {
                        Text(
                            "${item.targetWord.spanish} · ${item.targetWord.english}",
                            color = AccentPrimary,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                } else {
                    Text("Fill the blank", color = AccentPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                Text(stageTitle(state.currentStage), color = MutedText, style = MaterialTheme.typography.bodySmall)
            }

            if (showSpanish) {
                // Big, readable sentence with the target word highlighted so
                // the learner can always see what is being said.
                Text(
                    text = highlightTarget(item.spanishText, item.targetWord.spanish),
                    color = TextPrimary,
                    fontSize = 22.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Medium
                )
                if (showEnglish) {
                    Text(item.englishText, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            } else if (hideSpanish) {
                // Fill-the-blank: English context only; the Spanish stays hidden
                // until the answer is checked.
                Text(item.englishText, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Text("Complete the sentence below.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("🔊", fontSize = 36.sp)
                    Text(
                        "Listen first. Reveal the Spanish or English whenever you need it.",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TactileButton(
                    onClick = onReplay,
                    accent = AccentSecondary,
                    accentLip = AccentSecondaryLip,
                    contentColor = CanvasBackground,
                    minHeight = 46.dp,
                    modifier = Modifier.weight(1f)
                ) { Text("▶ Play sentence", fontWeight = FontWeight.Bold) }
                TactileButton(
                    onClick = onToggleSlowMode,
                    accent = SurfaceContainerHigh,
                    accentLip = BottomLip,
                    contentColor = TextPrimary,
                    minHeight = 46.dp,
                    modifier = Modifier.weight(1f)
                ) { Text(if (state.slowMode) "Normal speed" else "Slow 0.75×") }
            }

            if (blind && (!state.revealSpanish || !state.revealEnglish)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (!state.revealSpanish) {
                        OutlinedButton(onClick = onRevealSpanish, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) { Text("Reveal Spanish") }
                    }
                    if (!state.revealEnglish) {
                        OutlinedButton(onClick = onRevealEnglish, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) { Text("Reveal English") }
                    }
                }
            }

            if (!item.grammarNote.isBlank()) {
                HorizontalDivider(color = OutlineSubtle)
                Text(item.grammarNote, color = MutedText, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun stageTitle(stage: LessonPlanner.LessonStage): String = when (stage) {
    LessonPlanner.LessonStage.BLIND_LISTENING -> "Listen"
    LessonPlanner.LessonStage.SHADOWING -> "Speak"
    LessonPlanner.LessonStage.CLOZE_RECALL -> "Fill the blank"
    LessonPlanner.LessonStage.MICRO_RESPONSE -> "Real reply"
}

/** Highlights every occurrence of [target] inside [sentence] with the accent color. */
private fun highlightTarget(sentence: String, target: String): AnnotatedString = buildAnnotatedString {
    val cleanTarget = target.trim()
    if (cleanTarget.isEmpty()) {
        append(sentence)
        return@buildAnnotatedString
    }
    val lowerSentence = sentence.lowercase()
    val lowerTarget = cleanTarget.lowercase()
    var index = 0
    while (index < sentence.length) {
        val found = lowerSentence.indexOf(lowerTarget, index)
        if (found < 0) {
            append(sentence.substring(index))
            break
        }
        if (found > index) append(sentence.substring(index, found))
        withStyle(SpanStyle(color = AccentPrimary, fontWeight = FontWeight.Bold)) {
            append(sentence.substring(found, (found + cleanTarget.length).coerceAtMost(sentence.length)))
        }
        index = found + cleanTarget.length
    }
}

// ───────────────────────────── Stage 1: Listen ─────────────────────────────

@Composable
private fun BlindListeningPanel(
    state: LearnUiState,
    onRate: (FsrsRating) -> Unit,
    onAlreadyKnown: () -> Unit
) {
    StageCard(title = "Listen and understand", accent = AccentSecondary) {
        Text(
            "Play the sentence, then rate how well you understood it. Ratings schedule the word with FSRS.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FsrsButton("Again", FsrsRating.AGAIN, onRate, Modifier.weight(1f), DangerRed, DangerRedLip)
            FsrsButton("Hard", FsrsRating.HARD, onRate, Modifier.weight(1f), AccentPrimary, AccentPrimaryLip)
            FsrsButton("Good", FsrsRating.GOOD, onRate, Modifier.weight(1f), SuccessEmerald, SuccessEmeraldLip)
            FsrsButton("Easy", FsrsRating.EASY, onRate, Modifier.weight(1f), AccentSecondary, AccentSecondaryLip)
        }
        OutlinedButton(onClick = onAlreadyKnown, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
            Text("I already know this word")
        }
    }
}

@Composable
private fun FsrsButton(
    label: String,
    rating: FsrsRating,
    onRate: (FsrsRating) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = AccentSecondary,
    accentLip: Color = AccentSecondaryLip
) {
    TactileButton(
        onClick = { onRate(rating) },
        accent = accent,
        accentLip = accentLip,
        contentColor = CanvasBackground,
        modifier = modifier,
        minHeight = 46.dp
    ) { Text(label, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
}

// ───────────────────────────── Stage 2: Shadowing ─────────────────────────────

@Composable
private fun ShadowingPanel(
    state: LearnUiState,
    microphoneGranted: Boolean,
    onPermissionRequired: () -> Unit,
    onSamples: (FloatArray) -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onPhoneDictation: () -> Unit,
    onError: (String) -> Unit
) {
    StageCard(title = "Shadow the sentence", accent = SuccessEmerald) {
        Text(
            "Hold the button and repeat the sentence out loud with the same rhythm.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        HoldToSpeakButton(
            enabled = microphoneGranted && !state.shadowingBusy,
            label = if (state.shadowingBusy) "Checking your pronunciation…" else "Hold to Speak",
            onSamples = onSamples,
            onError = onError,
            onPermissionRequired = onPermissionRequired
        )
        if (state.shadowingBusy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(color = SuccessEmerald, modifier = Modifier.size(18.dp))
                Text("Transcribing your speech…", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        state.shadowingResult?.let { result ->
            Surface(color = SurfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Accuracy ${result.accuracyPercent}% · ${result.matchedCount} matched · ${result.missedCount} missed · ${result.offCount} close",
                        color = if (result.accuracyPercent >= 70) SuccessEmerald else AccentPrimary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text("You said: ${result.transcript.ifBlank { "(nothing recognized)" }}", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    result.wordDiffs.take(8).forEach { diff ->
                        val color = when (diff.status) {
                            ShadowingWordStatus.MATCHED -> SuccessEmerald
                            ShadowingWordStatus.OFF -> AccentPrimary
                            ShadowingWordStatus.MISSED -> DangerRed
                        }
                        Text("${diff.targetWord} → ${diff.spokenWord ?: "∅"}", color = color, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text("Try again") }
                TactileButton(
                    onClick = onContinue,
                    accent = SuccessEmerald,
                    accentLip = SuccessEmeraldLip,
                    contentColor = CanvasBackground,
                    modifier = Modifier.weight(1f),
                    minHeight = 46.dp
                ) { Text("Continue", fontWeight = FontWeight.Bold) }
            }
        }
        state.shadowingError?.let { error -> FeedbackText(error, DangerRed) }
        OutlinedButton(onClick = onPhoneDictation, modifier = Modifier.heightIn(min = 44.dp)) { Text("Use phone dictation") }
    }
}

// ───────────────────────────── Stage 3: Cloze ─────────────────────────────

@Composable
private fun ClozePanel(
    state: LearnUiState,
    challenge: ClozeChallenge,
    microphoneGranted: Boolean,
    onPermissionRequired: () -> Unit,
    onOption: (String) -> Unit,
    onSpeech: (FloatArray) -> Unit,
    onContinue: () -> Unit,
    onPhoneDictation: () -> Unit,
    onError: (String) -> Unit
) {
    StageCard(title = "Fill the blank", accent = AccentPrimary) {
        Text(challenge.maskedSpanish, color = TextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

        // Options are neutral until the learner has submitted; only then do
        // they pre-highlight green/red. This avoids hinting the answer.
        challenge.options.take(4).forEach { option ->
            val result = state.clozeResult
            val submitted = result != null
            val isChosen = submitted && option.trim().equals(result?.submittedAnswer?.trim(), ignoreCase = true)
            val isAnswer = submitted && option.trim().equals(result?.correctAnswer?.trim(), ignoreCase = true)
            val container = when {
                !submitted -> SurfaceContainerHigh
                isAnswer -> SuccessEmerald
                isChosen -> DangerRed
                else -> SurfaceContainerLow
            }
            val contentColor = if (submitted && (isAnswer || isChosen)) CanvasBackground else TextPrimary
            Surface(
                color = container,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, OutlineSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .then(
                        if (!submitted) Modifier.clickable { onOption(option) } else Modifier
                    )
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                    Text(option, color = contentColor, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (state.clozeBusy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(color = AccentPrimary, modifier = Modifier.size(18.dp))
                Text("Checking your speech…", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }

        HoldToSpeakButton(
            enabled = microphoneGranted && !state.clozeBusy,
            label = "Say the answer",
            onSamples = onSpeech,
            onError = onError,
            onPermissionRequired = onPermissionRequired
        )

        state.clozeResult?.let { result ->
            FeedbackText(
                if (result.correct) "¡Correcto! ${result.correctAnswer}" else "You said \"${result.submittedAnswer}\" · answer: ${result.correctAnswer}",
                if (result.correct) SuccessEmerald else DangerRed
            )
            TactileButton(
                onClick = onContinue,
                accent = SuccessEmerald,
                accentLip = SuccessEmeraldLip,
                contentColor = CanvasBackground
            ) { Text("Continue", fontWeight = FontWeight.Bold) }
        }

        if (!state.error.isNullOrBlank()) {
            FeedbackText(state.error ?: "", DangerRed)
        }
        OutlinedButton(onClick = onPhoneDictation, modifier = Modifier.heightIn(min = 44.dp)) { Text("Use phone dictation") }
    }
}

// ───────────────────────────── Stage 4: Micro-response ─────────────────────────────

@Composable
private fun MicroResponsePanel(
    state: LearnUiState,
    microphoneGranted: Boolean,
    onPermissionRequired: () -> Unit,
    onSamples: (FloatArray) -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onPhoneDictation: () -> Unit,
    onError: (String) -> Unit
) {
    StageCard(title = "Answer in Spanish", accent = AccentSecondary) {
        when {
            state.microQuestionBusy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(color = AccentSecondary, modifier = Modifier.size(18.dp))
                Text("Preparing your question…", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
            !state.microQuestion.isNullOrBlank() -> {
                Text(state.microQuestion ?: "", color = TextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                state.microQuestionEnglishGloss?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
            }
            !state.microQuestionError.isNullOrBlank() -> {
                FeedbackText(state.microQuestionError ?: "", DangerRed)
                OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 44.dp)) { Text("Retry question") }
            }
            else -> Text("Question unavailable. Retry to fetch a new one.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }

        HoldToSpeakButton(
            enabled = microphoneGranted && !state.microBusy,
            label = if (state.microBusy) "Checking your reply…" else "Hold to reply",
            onSamples = onSamples,
            onError = onError,
            onPermissionRequired = onPermissionRequired
        )

        if (state.microBusy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(color = AccentSecondary, modifier = Modifier.size(18.dp))
                Text("Thinking about your reply…", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }

        state.microFeedback?.let { feedback ->
            Surface(color = SurfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("You said: ${feedback.transcriptSpanish}", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    Text(feedback.feedbackLineSpanish, color = TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    feedback.recastSpanish?.takeIf { it.isNotBlank() }?.let {
                        Text("Better: $it", color = SuccessEmerald, style = MaterialTheme.typography.bodyMedium)
                    }
                    feedback.explanationShort?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                    feedback.englishGloss?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text("Try another") }
                TactileButton(
                    onClick = onContinue,
                    accent = SuccessEmerald,
                    accentLip = SuccessEmeraldLip,
                    contentColor = CanvasBackground,
                    modifier = Modifier.weight(1f),
                    minHeight = 46.dp
                ) { Text("Continue", fontWeight = FontWeight.Bold) }
            }
        }

        if (!state.microError.isNullOrBlank()) {
            FeedbackText(state.microError ?: "", DangerRed)
        }
        OutlinedButton(onClick = onPhoneDictation, modifier = Modifier.heightIn(min = 44.dp)) { Text("Use phone dictation") }
    }
}

// ───────────────────────────── Shared pieces ─────────────────────────────

// ───────────────────────────── Stage 3b: Translate (word bank) ─────────────────────────────

@Composable
private fun TranslateExercise(
    state: LearnUiState,
    item: LessonItem,
    onPlace: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onCheck: () -> Unit,
    onContinue: () -> Unit,
    onSpeak: (String) -> Unit
) {
    val checked = state.translateChecked
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Translate this sentence",
            color = AccentPrimary,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        // Character + speech bubble with the Spanish sentence.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(AccentPrimary.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center
            ) { Text("👩🏽", fontSize = 28.sp) }
            Surface(
                color = Color(0xFF182026),
                shape = RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 16.dp),
                border = BorderStroke(1.dp, OutlineSubtle),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Surface(
                        onClick = { onSpeak(item.spanishText) },
                        shape = CircleShape,
                        color = AccentSecondary.copy(alpha = 0.16f),
                        modifier = Modifier.size(30.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Text("🔊", fontSize = 13.sp) } }
                    FlowRowWords(
                        text = item.spanishText,
                        color = TextPrimary,
                        onWordTap = { word -> onSpeak(word) }
                    )
                }
            }
        }

        // Ruled answer area: assembled English pills over ruled lines.
        Surface(
            color = SurfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, OutlineSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.translatePlaced.isEmpty()) {
                    Text("Tap the words below to build the English sentence.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.translatePlaced.forEachIndexed { placedIndex, bankIndex ->
                        val word = state.translateBank.getOrNull(bankIndex).orEmpty()
                        Surface(
                            onClick = { onRemove(placedIndex) },
                            shape = RoundedCornerShape(10.dp),
                            color = SurfaceContainerHigh,
                            border = BorderStroke(1.dp, AccentPrimary.copy(alpha = 0.5f))
                        ) {
                            Text(word, color = TextPrimary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                    }
                }
                repeat(2) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(OutlineSubtle))
                }
            }
        }

        // Word bank: used words stay in place but dim out.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            state.translateBank.forEachIndexed { index, word ->
                val used = index in state.translatePlaced
                Surface(
                    onClick = { if (!used) onPlace(index) },
                    enabled = !used && checked == null,
                    shape = RoundedCornerShape(10.dp),
                    color = if (used) SurfaceContainerLow else SurfaceContainerHigh,
                    border = BorderStroke(1.dp, if (used) OutlineSubtle.copy(alpha = 0.4f) else OutlineStrong),
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text(
                        word,
                        color = if (used) MutedText.copy(alpha = 0.35f) else TextPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (checked == null) {
            TactileButton(
                onClick = onCheck,
                enabled = state.translatePlaced.isNotEmpty(),
                accent = AccentPrimary,
                accentLip = AccentPrimaryLip,
                contentColor = CanvasBackground,
                minHeight = 54.dp,
                modifier = Modifier.fillMaxWidth()
            ) { Text("CHECK", fontWeight = FontWeight.Bold) }
        } else {
            Surface(
                color = (if (checked) SuccessEmerald else DangerRed).copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, (if (checked) SuccessEmerald else DangerRed).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        if (checked) "Nicely done" else "Almost!",
                        color = if (checked) SuccessEmerald else DangerRed,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (!checked) {
                        Text("Correct translation: ${item.englishText}", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            TactileButton(
                onClick = onContinue,
                accent = SuccessEmerald,
                accentLip = SuccessEmeraldLip,
                contentColor = CanvasBackground,
                minHeight = 54.dp,
                modifier = Modifier.fillMaxWidth()
            ) { Text("CONTINUE", fontWeight = FontWeight.Bold) }
        }
    }
}

// ───────────────────────────── Stage 4b: Complete the chat ─────────────────────────────

@Composable
private fun ChatExercise(
    state: LearnUiState,
    item: LessonItem,
    onSelect: (Int) -> Unit,
    onBookmark: () -> Unit,
    onContinue: () -> Unit,
    onSpeak: (String) -> Unit,
    onRetry: () -> Unit
) {
    val selected = state.chatSelectedIndex?.let { state.chatChoices.getOrNull(it) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Complete the chat",
                color = AccentPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
        }

        // Incoming tutor message (left).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            ChatAvatar(face = "👩🏽", accent = SuccessEmerald)
            Surface(
                color = Color(0xFF182026),
                shape = RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 16.dp),
                border = BorderStroke(1.dp, OutlineSubtle),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Tutor", color = SuccessEmerald, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Surface(
                            onClick = { onSpeak(state.chatIncoming) },
                            shape = CircleShape,
                            color = SuccessEmerald.copy(alpha = 0.16f),
                            modifier = Modifier.size(28.dp)
                        ) { Box(contentAlignment = Alignment.Center) { Text("🔊", fontSize = 12.sp) } }
                    }
                    if (state.chatPreparing) {
                        Text("Preparing the conversation…", color = MutedText, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            state.chatIncoming.ifBlank { item.spanishText },
                            color = TextPrimary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }

        // User reply bubble (right).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Surface(
                color = if (selected != null) AccentSecondary.copy(alpha = 0.18f) else SurfaceContainerLow,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomEnd = 16.dp, bottomStart = 16.dp),
                border = BorderStroke(1.dp, if (selected != null) AccentSecondary.copy(alpha = 0.55f) else OutlineSubtle),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    selected?.spanish ?: "Tap a reply below…",
                    color = if (selected != null) TextPrimary else MutedText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
            ChatAvatar(face = "👨🏽", accent = AccentPrimary)
        }

        if (state.chatError != null) {
            FeedbackText(state.chatError ?: "", DangerRed)
            OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 44.dp)) { Text("Retry chat") }
        }

        // Two stacked Spanish choices.
        state.chatChoices.forEachIndexed { index, choice ->
            val isSelected = state.chatSelectedIndex == index
            Surface(
                onClick = { onSelect(index) },
                enabled = state.chatSelectedIndex == null,
                shape = RoundedCornerShape(14.dp),
                color = when {
                    isSelected && choice.correct -> SuccessEmerald.copy(alpha = 0.18f)
                    isSelected -> DangerRed.copy(alpha = 0.16f)
                    else -> SurfaceContainerHigh
                },
                border = BorderStroke(
                    1.dp,
                    when {
                        isSelected && choice.correct -> SuccessEmerald
                        isSelected -> DangerRed
                        else -> OutlineSubtle
                    }
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Text(
                    choice.spanish,
                    color = TextPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }

        // Feedback drawer + meaning + bookmark.
        if (selected != null) {
            Surface(
                color = Color(0xFF0E2B1E),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, SuccessEmerald.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                if (selected.correct) "Nicely done." else "Not quite - here's the meaning:",
                                color = SuccessEmerald,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text("Meaning: ${selected.english}", color = TextPrimary, style = MaterialTheme.typography.bodySmall)
                        }
                        Surface(
                            onClick = onBookmark,
                            shape = CircleShape,
                            color = if (state.chatBookmarked) AccentPrimary.copy(alpha = 0.25f) else SurfaceContainerHigh,
                            border = BorderStroke(1.dp, if (state.chatBookmarked) AccentPrimary else OutlineSubtle),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(if (state.chatBookmarked) "🔖" else "☆", fontSize = 18.sp, color = if (state.chatBookmarked) AccentPrimary else TextSecondary)
                            }
                        }
                    }
                    TactileButton(
                        onClick = onContinue,
                        accent = SuccessEmerald,
                        accentLip = SuccessEmeraldLip,
                        contentColor = CanvasBackground,
                        minHeight = 50.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("CONTINUE", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
private fun ChatAvatar(face: String, accent: Color) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.2f))
            .border(1.dp, accent.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center
    ) { Text(face, fontSize = 18.sp) }
}

/** Dotted-underline Spanish words; tapping speaks the word. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowWords(text: String, color: Color, onWordTap: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        com.localspanish.accelerator.domain.lesson.SpanishTokenization.wordTokens(text).forEach { token ->
            Text(
                token.text,
                color = color,
                style = MaterialTheme.typography.bodyMedium,
                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                modifier = Modifier
                    .clickable { onWordTap(token.text) }
                    .padding(horizontal = 1.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun StageCard(title: String, accent: Color, content: @Composable () -> Unit) {
    TactileCard(accent = accent, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, color = accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun FeedbackText(message: String, color: Color) {
    Surface(color = color.copy(alpha = 0.12f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            message,
            color = color,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun ErrorBanner(state: LearnUiState, onOpenSettings: () -> Unit) {
    val error = state.error ?: state.audioError
    if (error.isNullOrBlank()) return
    Surface(color = DangerRed.copy(alpha = 0.12f), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(error, color = DangerRed, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 40.dp)) { Text("Open Settings") }
        }
    }
}
