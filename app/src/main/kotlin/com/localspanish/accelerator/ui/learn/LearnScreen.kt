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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
            ItemCard(
                state = state,
                item = item,
                onReplay = onReplay,
                onToggleSlowMode = onToggleSlowMode,
                onRevealSpanish = onRevealSpanish,
                onRevealEnglish = onRevealEnglish
            )

            when (state.currentStage) {
                LessonPlanner.LessonStage.BLIND_LISTENING -> BlindListeningPanel(
                    state = state,
                    onRate = onRate,
                    onAlreadyKnown = onAlreadyKnown
                )
                LessonPlanner.LessonStage.SHADOWING -> ShadowingPanel(
                    state = state,
                    microphoneGranted = microphoneGranted,
                    onPermissionRequired = onPermissionRequired,
                    onSamples = onShadowingSamples,
                    onRetry = onShadowingRetry,
                    onContinue = onShadowingContinue,
                    onPhoneDictation = onPhoneDictation,
                    onError = onSpeechError
                )
                LessonPlanner.LessonStage.CLOZE_RECALL -> ClozePanel(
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
                LessonPlanner.LessonStage.MICRO_RESPONSE -> MicroResponsePanel(
                    state = state,
                    microphoneGranted = microphoneGranted,
                    onPermissionRequired = onPermissionRequired,
                    onSamples = onMicroSamples,
                    onContinue = onMicroContinue,
                    onRetry = onMicroRetry,
                    onPhoneDictation = onPhoneDictation,
                    onError = onSpeechError
                )
            }

            ErrorBanner(state = state, onOpenSettings = onOpenSettings)
        }
    }
}

@Composable
private fun LessonHud(state: LearnUiState) {
    val stageLabel = stageTitle(state.currentStage)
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
                Text("Lesson", color = MutedText, style = MaterialTheme.typography.bodySmall)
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
