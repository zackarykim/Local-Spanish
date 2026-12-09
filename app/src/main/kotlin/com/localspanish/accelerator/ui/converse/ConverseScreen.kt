package com.localspanish.accelerator.ui.converse

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.domain.ai.TutorRole
import com.localspanish.accelerator.speech.ConverseCallSummary
import com.localspanish.accelerator.speech.ConversePhase
import com.localspanish.accelerator.speech.ConverseScenario
import com.localspanish.accelerator.speech.ConverseSessionController
import com.localspanish.accelerator.speech.ConverseSubtitle
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.AccentSecondaryLip
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OledCanvas
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SubtleBorder
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.ui.setup.ModelRequiredPrompt
import com.localspanish.accelerator.models.ModelKind

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConverseScreen(
    onOpenMistakeReview: () -> Unit = {},
    onSpeakingOrListening: () -> Unit = {},
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as SpanishAcceleratorApp
    val viewModel: ConverseViewModel = viewModel(factory = ConverseViewModelFactory(app))
    val state by viewModel.state.collectAsState()

    var microphoneGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    // Runs after the user answers the RECORD_AUDIO dialog: grant -> pending
    // action (start/resume), deny -> visible error instead of a dead button.
    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneGranted = granted
        val action = pendingMicAction
        pendingMicAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.reportError("Microphone permission denied. Enable it in Settings to talk with the tutor.")
        }
    }

    var callSummary by remember { mutableStateOf<ConverseCallSummary?>(null) }
    var showCallSummary by remember { mutableStateOf(false) }
    var missingModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var missingVoiceModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelCheckCompleted by remember { mutableStateOf(false) }
    var typedTurn by remember { mutableStateOf("") }

    fun requestMicIfNeeded(onGranted: () -> Unit) {
        if (microphoneGranted) onGranted() else {
            pendingMicAction = onGranted
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Phone dictation: fills the text box so the turn can be edited and sent
    // even when the bundled ASR/VAD models are missing.
    val dictationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val transcript = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (transcript.isBlank()) {
            viewModel.reportError("Phone dictation returned no words. Type your turn instead.")
        } else {
            typedTurn = transcript
        }
    }
    fun launchDictation() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-MX")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla en español")
        }
        val resolver = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        if (resolver == null) {
            viewModel.reportError("Phone dictation is not available on this device. Type your turn instead.")
        } else {
            runCatching { dictationLauncher.launch(intent) }
                .onFailure { viewModel.reportError("Phone dictation could not open. Type your turn instead.") }
        }
    }

    LaunchedEffect(Unit) {
        val missingKinds = try {
            app.container.modelStorageManager.missingRequired(setOf(ModelKind.LLM, ModelKind.TTS))
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (_: Throwable) {
            listOf(ModelKind.LLM, ModelKind.TTS)
        }
        missingModels = missingKinds.map { it.title }
        missingVoiceModels = try {
            app.container.modelStorageManager.missingRequired(setOf(ModelKind.ASR, ModelKind.VAD)).map { it.title }
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (_: Throwable) {
            emptyList()
        }
        modelCheckCompleted = true
    }

    LaunchedEffect(state.phase) {
        if (state.phase == ConversePhase.LISTENING || state.phase == ConversePhase.SPEAKING || state.phase == ConversePhase.THINKING) {
            onSpeakingOrListening()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) viewModel.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.close()
        }
    }

    if (modelCheckCompleted && missingModels.isNotEmpty()) {
        ModelRequiredPrompt(
            title = "Converse needs local models",
            missingModels = missingModels,
            onOpenSettings = onOpenSettings
        )
        return
    }

    Surface(color = OledCanvas, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = SurfaceContainerHigh,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(2.dp, OutlineSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Converse", color = OffWhiteText, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Speak naturally. Get recasts, mistake review, and local feedback.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
            }
            // Scenario pills before / during calls.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ConverseScenario.entries.forEach { scenario ->
                    val selected = state.scenario == scenario
                    Surface(
                        onClick = { viewModel.setScenario(scenario) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) AccentSecondary else ElevatedCard,
                        contentColor = if (selected) Color(0xFF07130E) else OffWhiteText,
                        border = BorderStroke(1.dp, if (selected) AccentSecondary else OutlineSubtle),
                        modifier = Modifier.heightIn(min = 52.dp)
                    ) {
                        Text(scenario.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                    }
                }
            }

            ConverseOrb(phase = state.phase, modifier = Modifier.weight(1f).fillMaxWidth())

            if (missingVoiceModels.isNotEmpty()) {
                Surface(color = AmberAccent.copy(alpha = 0.12f), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, AmberAccent.copy(alpha = 0.45f)), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Voice input needs ${missingVoiceModels.joinToString(", ")}. You can still type your turn or use phone dictation.",
                        color = AmberAccent,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            // Always-visible turn status: what the tutor heard, what phase
            // we're in, and a retry path. Never a silent "Listening" screen.
            Surface(
                color = SurfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, OutlineSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val phaseHint = when (state.phase) {
                        ConversePhase.LISTENING -> if (state.muted) "Muted. Tap Unmute, then speak." else "Listening… speak in Spanish, then tap Done speaking."
                        ConversePhase.THINKING -> "Thinking locally… building a reply."
                        ConversePhase.SPEAKING -> "Tutor is speaking… tap Stop to interrupt."
                        ConversePhase.PAUSED -> "Call paused. Tap Resume to continue."
                    }
                    Text(phaseHint, color = MutedText, style = MaterialTheme.typography.bodySmall)
                    state.currentTranscript?.takeIf { it.isNotBlank() }?.let {
                        Text("You: $it", color = OffWhiteText, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    }
                    val lastReply = state.lastReplySpanish
                    if (lastReply.isNotBlank()) {
                        Text("Tutor: $lastReply", color = OffWhiteText, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                    }
                }
            }

            if (state.error != null) {
                Surface(color = DangerRed.copy(alpha = 0.10f), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.45f)), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.error.orEmpty(), color = DangerRed, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                        OutlinedButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 44.dp)) {
                            Text("Open Settings")
                        }
                    }
                }
            }

            if (!state.active) {
        // Start-call button: only a tap starts a call (never auto-start on
        // tab open). Permission is requested first when needed.
        TactileButton(
            onClick = {
                requestMicIfNeeded { viewModel.launch { viewModel.start() } }
            },
            accent = AccentSecondary,
            accentLip = AccentSecondaryLip,
            contentColor = Color(0xFF07130E),
            minHeight = 52.dp,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Start Call", fontWeight = FontWeight.Bold) }
            } else {
                Surface(
                    color = SurfaceContainerLow,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(2.dp, OutlineSubtle),
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Typed / dictated turn: keeps Converse working even if
                        // the mic or on-device ASR is unavailable.
                        OutlinedTextField(
                            value = typedTurn,
                            onValueChange = { typedTurn = it.take(300) },
                            label = { Text("Type your Spanish turn") },
                            placeholder = { Text("Hola, ¿cómo estás?") },
                            minLines = 1,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { requestMicIfNeeded { launchDictation() } },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) { Text("Dictation", maxLines = 1) }
                            TactileButton(
                                onClick = {
                                    val text = typedTurn.trim()
                                    typedTurn = ""
                                    viewModel.sendTextTurn(text)
                                },
                                enabled = typedTurn.isNotBlank(),
                                accent = AccentSecondary,
                                accentLip = AccentSecondaryLip,
                                contentColor = Color(0xFF07130E),
                                minHeight = 48.dp,
                                modifier = Modifier.weight(1f)
                            ) { Text("Send turn", fontWeight = FontWeight.Bold, maxLines = 1) }
                        }
                        if (state.phase == ConversePhase.PAUSED) {
                            TactileButton(
                                onClick = { requestMicIfNeeded { viewModel.resume() } },
                                accent = EmeraldAccent,
                                accentLip = Color(0xFF46A302),
                                contentColor = Color(0xFF07130E),
                                minHeight = 52.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Resume") }
                        }
                        if (state.phase == ConversePhase.LISTENING && state.muted) {
                            TactileButton(
                                onClick = viewModel::toggleMuted,
                                accent = EmeraldAccent,
                                accentLip = Color(0xFF46A302),
                                contentColor = Color(0xFF07130E),
                                minHeight = 52.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Unmute to speak", fontWeight = FontWeight.Bold) }
                        }
                        if (state.phase == ConversePhase.LISTENING && !state.muted) {
                            TactileButton(
                                onClick = { viewModel.sendCurrentTurn() },
                                accent = AccentSecondary,
                                accentLip = AccentSecondaryLip,
                                contentColor = Color(0xFF07130E),
                                minHeight = 52.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Done speaking / Send turn", fontWeight = FontWeight.Bold) }
                        }
                        if (state.phase == ConversePhase.SPEAKING || state.phase == ConversePhase.THINKING) {
                            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = viewModel::onTapToInterruptOrSend, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                                    Text("Stop", maxLines = 1)
                                }
                                OutlinedButton(onClick = viewModel::replayLastReply, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                                    Text("Replay reply", maxLines = 1)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = viewModel::toggleMuted, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                                Text(if (state.muted) "Unmute" else "Mute", maxLines = 1)
                            }
                            OutlinedButton(onClick = viewModel::toggleSubtitles, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                                Text(if (state.showSubtitles) "Hide Subtitles" else "Subtitles", maxLines = 1)
                            }
                        }
                        TactileButton(
                            onClick = {
                                viewModel.launch {
                                    callSummary = viewModel.endCall()
                                    showCallSummary = true
                                }
                            },
                            accent = AmberAccent,
                            accentLip = Color(0xFFCC7800),
                            contentColor = Color(0xFF111111),
                            minHeight = 52.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("End Call") }
                    }
                }
            }
        }
    }

    if (state.showSubtitles) {
        ModalBottomSheet(
            onDismissRequest = viewModel::toggleSubtitles,
            containerColor = ElevatedCard,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
        ) {
            SubtitleDrawer(state.subtitles)
        }
    }

    if (showCallSummary) {
        ModalBottomSheet(
            onDismissRequest = { showCallSummary = false },
            containerColor = ElevatedCard,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            CallSummaryPanel(
                summary = callSummary,
                onOpenMistakeReview = {
                    showCallSummary = false
                    onOpenMistakeReview()
                },
                onDismiss = { showCallSummary = false }
            )
        }
    }
}

@Composable
private fun ConverseOrb(phase: ConversePhase, modifier: Modifier = Modifier) {
    val infinite = rememberInfiniteTransition(label = "converse-orb")
    val pulse by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = if (phase == ConversePhase.PAUSED) 0.94f else 1.08f,
        animationSpec = infiniteRepeatable(tween(if (phase == ConversePhase.THINKING) 520 else 850), RepeatMode.Reverse),
        label = "pulse"
    )
    val accent = when (phase) {
        ConversePhase.LISTENING -> EmeraldAccent
        ConversePhase.THINKING -> AmberAccent
        ConversePhase.SPEAKING -> AccentSecondary
        ConversePhase.PAUSED -> SubtleBorder
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(
            modifier = Modifier
                .size(154.dp)
                .scale(if (phase == ConversePhase.PAUSED) 0.94f else pulse)
                .background(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.35f), accent.copy(alpha = 0.08f), OledCanvas)),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(82.dp).background(accent.copy(alpha = 0.28f), CircleShape), contentAlignment = Alignment.Center) {
                Text(if (phase == ConversePhase.PAUSED) "Paused" else phase.title, color = OffWhiteText, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(phase.title, color = OffWhiteText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Speak naturally. Replies + feedback happen offline.", color = MutedText, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SubtitleDrawer(subtitles: List<ConverseSubtitle>) {
    val listState = rememberLazyListState()
    LaunchedEffect(subtitles.size) {
        if (subtitles.isNotEmpty()) runCatching { listState.animateScrollToItem(subtitles.lastIndex) }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Subtitles", color = OffWhiteText, style = MaterialTheme.typography.titleMedium)
        Text("Ear-first practice: hidden until you open this drawer. Swipe up/down; content scrolls.", color = MutedText, style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().height(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(subtitles, key = { it.id }) { subtitle -> SubtitleRow(subtitle) }
        }
    }
}

@Composable
private fun SubtitleRow(subtitle: ConverseSubtitle) {
    val isUser = subtitle.role == TutorRole.USER
    Card(
        colors = CardDefaults.cardColors(containerColor = if (isUser) SurfaceContainerHigh else SurfaceContainerLow),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (isUser) "You" else "Tutor", color = if (isUser) EmeraldAccent else AmberAccent, style = MaterialTheme.typography.labelLarge)
            Text(subtitle.spanishText, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
            subtitle.englishGloss?.let { Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall) }
            subtitle.recastSpanish?.let { Text("Recast: $it", color = AmberAccent, style = MaterialTheme.typography.bodySmall) }
            subtitle.explanationShort?.let { Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
        }
    }
}

@Composable
private fun CallSummaryPanel(summary: ConverseCallSummary?, onOpenMistakeReview: () -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Call Summary + Mistake Review", color = OffWhiteText, style = MaterialTheme.typography.headlineSmall)
        Text(summary?.scenario?.title ?: ConverseScenario.FREE_CHAT.title, color = MutedText, style = MaterialTheme.typography.bodySmall)
        SummaryStat("Turns completed", "${summary?.turnsCompleted ?: 0}")
        SummaryStat("Listening", "${summary?.listeningSeconds ?: 0}s")
        SummaryStat("Speaking", "${summary?.speakingSeconds ?: 0}s")
        SummaryStat("Mistakes logged", "${summary?.mistakesLoggedThisCall ?: 0}")
        SummaryStat("Unresolved mistakes this call", "${summary?.mistakes?.count { !it.resolved } ?: 0}")
        SummaryStat("Elapsed", "${summary?.elapsedSeconds ?: 0}s")

        if (!summary?.mistakes.isNullOrEmpty()) {
            HorizontalDivider(color = SubtleBorder)
            summary.mistakes.take(4).forEach { mistake -> MistakePreview(mistake) }
        }

        Button(onClick = onOpenMistakeReview, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))) {
            Text("Review Mistakes")
        }
        OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Close") }
    }
}

@Composable
private fun MistakePreview(mistake: MistakeLogEntity) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(mistake.userSpokenText, color = MutedText, style = MaterialTheme.typography.bodySmall)
        Text(mistake.correctedSpanishText, color = EmeraldAccent, style = MaterialTheme.typography.bodyMedium)
        Text(mistake.explanationShort, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2)
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = MutedText, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, color = OffWhiteText, fontWeight = FontWeight.SemiBold)
    }
}
