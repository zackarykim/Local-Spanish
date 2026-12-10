package com.localspanish.accelerator.ui.setup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.localspanish.accelerator.models.CopyResult
import com.localspanish.accelerator.models.LlmModelPreset
import com.localspanish.accelerator.models.ModelAssetSlot
import com.localspanish.accelerator.models.ModelDownloadManager
import com.localspanish.accelerator.models.ModelDownloadProgress
import com.localspanish.accelerator.models.ModelDownloadStatus
import com.localspanish.accelerator.models.ModelKind
import com.localspanish.accelerator.models.ModelManifest
import com.localspanish.accelerator.models.ModelSlot
import com.localspanish.accelerator.models.ModelStorageManager
import com.localspanish.accelerator.models.NetworkType
import com.localspanish.accelerator.models.RamStatus
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.speech.SpanishTtsVoiceSelector
import com.localspanish.accelerator.speech.SpanishVoicePreferences
import com.localspanish.accelerator.speech.synthesizeWithAndroidSystemTts
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OledCanvas
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SubtleBorder
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TextSecondary
import java.io.File
import java.util.Locale

@Composable
fun FirstRunModelSetupScreen(
    onContinue: () -> Unit = {},
    downloadManager: ModelDownloadManager? = null
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val modelStorage = remember { ModelStorageManager(appContext) }
    val downloadManager = remember {
        downloadManager ?: ModelDownloadManager(
            context,
            modelStorage,
            warmUpRuntime = {} // app-level manager owns warm-up
        )
    }

    var slots by remember { mutableStateOf<List<ModelSlot>>(emptyList()) }
    var ramStatus by remember { mutableStateOf(modelStorage.deviceRamStatus()) }
    var refreshTick by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf("Choose local model files or folders. Nothing is downloaded unless you tap Download.") }
    var pickedKind by remember { mutableStateOf(ModelKind.LLM) }
    var microphoneGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }

    val state by downloadManager.state.collectAsState()
    var scanRequested by remember { mutableStateOf(false) }
    val setupViewModel = remember { ModelSetupViewModel(appContext, downloadManager) }
    val setupError by setupViewModel.errorMessage.collectAsState()

    fun refresh() {
        refreshTick += 1
        scanRequested = true
    }

    fun reportCopy(result: CopyResult) {
        message = result.message
        refresh()
    }

    LaunchedEffect(refreshTick) {
        try {
            slots = withContext(Dispatchers.IO) { modelStorage.scanModelSlots() }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            message = "Model scan failed. Retry; diagnostics saved."
            setupViewModel.reportError(t)
            slots = emptyList()
        }
        ramStatus = modelStorage.deviceRamStatus()
        scanRequested = false
    }

    // Settings checks local models; downloads begin only from explicit user actions.
    LaunchedEffect(Unit) { setupViewModel.checkLocalModels() }

    val missingSlots = state.perSlot.values.filter { it.status != ModelDownloadStatus.READY }
    val missingCount = missingSlots.size
    val allReady = missingCount == 0
    val activeDownloads = missingSlots.filter {
        it.status == ModelDownloadStatus.DOWNLOADING ||
            it.status == ModelDownloadStatus.VERIFYING_EXTRACTING ||
            it.status == ModelDownloadStatus.PAUSED ||
            it.status == ModelDownloadStatus.ERROR
    }

    val singleDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            reportCopy(modelStorage.copyFromDocument(uri))
        }
    }

    val documentTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            reportCopy(modelStorage.copyFromDocumentTree(uri))
        }
    }

    val microphonePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneGranted = granted
        message = if (granted) "Microphone permission granted." else "Microphone permission is needed for shadowing and voice chat."
    }

    fun downloadMissing(kind: ModelKind) {
        downloadManager.startDownloadMissingKind(kind)
        message = "Downloading missing ${kind.title} model…"
    }

    Scaffold(
        containerColor = OledCanvas,
        bottomBar = {
            Surface(color = OledCanvas, tonalElevation = 0.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Only in-flight/failed downloads get progress rows; idle missing
                    // models stay as one compact Download button below.
                    if (activeDownloads.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(activeDownloads, key = { it.slot.name }) { progress ->
                                ModelDownloadRow(progress, downloadManager)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { downloadManager.resume() },
                                enabled = activeDownloads.any { it.status == ModelDownloadStatus.PAUSED },
                                modifier = Modifier.weight(1f).height(52.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF07130E))
                            ) { Text("Resume All") }
                            Button(
                                onClick = { downloadManager.cancel() },
                                modifier = Modifier.weight(1f).height(52.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White)
                            ) { Text("Cancel All") }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { refresh() },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            border = BorderStroke(1.dp, SubtleBorder)
                        ) { Text("Rescan") }
                    }
                    if (!allReady) {
                        Button(
                            onClick = { downloadManager.startDownloadMissing() },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                        ) { Text("Download $missingCount Missing Model(s)") }
                    }
                    Text(
                        text = setupError ?: message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (setupError != null || !allReady) MutedText else EmeraldAccent,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    ) { innerPadding ->
        var developerExpanded by remember { mutableStateOf(false) }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(OledCanvas)
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "what_each_model_does") {
                Surface(
                    color = SurfaceContainerLow,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, OutlineSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("What each model does", color = OffWhiteText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("• ${ModelKind.LLM.title} - needed for lessons, podcasts, and Converse.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        Text("• ${ModelKind.TTS.title} - needed to hear the tutor; without it you can still read.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        Text("• ${ModelKind.ASR.title} - needed for in-app voice input; phone dictation works without it.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        Text("• ${ModelKind.VAD.title} - helps Converse know when you stopped speaking.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        Text("Everything runs offline; downloads happen only when you tap Download.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item(key = "active_ai_brain") {
                Surface(
                    color = SurfaceContainerHigh,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(2.dp, OutlineSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Settings & AI Models",
                            style = MaterialTheme.typography.headlineSmall,
                            color = OffWhiteText,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Active AI Brain (LLM Speed vs. Quality)",
                            style = MaterialTheme.typography.titleMedium,
                            color = OffWhiteText,
                            fontWeight = FontWeight.Bold
                        )
                        LlmModelPresetPicker(downloadManager, onModelsChanged = { refresh() })
                        Text(
                            text = "100% offline · models are not bundled · downloads happen only when you tap Download.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText
                        )
                    }
                }
            }

            item(key = "voice_speech_models_header") {
                Text(
                    "Voice & Speech Models",
                    color = OffWhiteText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            item(key = "spanish_tutor_voice") { SpanishTutorVoiceCard() }
            items(
                slots.filter { it.kind != ModelKind.LLM },
                key = { it.kind.name }
            ) { slot ->
                ModelSlotCard(
                    slot = slot,
                    onPickFile = {
                        pickedKind = slot.kind
                        singleDocumentLauncher.launch(arrayOf("*/*"))
                    },
                    onPickFolder = {
                        pickedKind = slot.kind
                        documentTreeLauncher.launch(null)
                    },
                    download = { downloadManager.startDownloadMissingKind(slot.kind) },
                    downloadManager = downloadManager
                )
            }

            item(key = "model_storage_cleanup") {
                ModelStorageCleanupPanel(
                    modelStorage = modelStorage,
                    downloadManager = downloadManager,
                    refreshTick = refreshTick,
                    onChanged = { refresh() }
                )
            }

            item(key = "diagnostics_header") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Developer Diagnostics",
                        color = if (developerExpanded) EmeraldAccent else TextSecondary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { developerExpanded = !developerExpanded }.weight(1f)
                    )
                    Text(if (developerExpanded) "hide" else "show", color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
                if (developerExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        RamStatusCard(ramStatus)
                        ModelDirectoriesCard(modelStorage, slots.firstOrNull())
                        AiSelfTestPanel()
                        CrashLogViewer()
                    }
                }
            }

            item(key = "permissions") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        enabled = !microphoneGranted,
                        modifier = Modifier.weight(1f).height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                    ) { Text(if (microphoneGranted) "Mic Ready" else "Mic Permission") }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        OutlinedButton(
                            onClick = { openAllFilesAccessSettings(context) },
                            modifier = Modifier.weight(1f).height(52.dp),
                            border = BorderStroke(1.dp, SubtleBorder)
                        ) { Text(if (modelStorage.hasAllFilesAccess()) "Storage Access" else "Grant Storage") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelDownloadRow(
    progress: ModelDownloadProgress,
    downloadManager: ModelDownloadManager
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val pct = progress.percentage ?: 0
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(progress.slot.title, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
            Text("${pct}%", color = AmberAccent, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
        }
        LinearProgressIndicator(
            progress = pct / 100f,
            color = AmberAccent,
            trackColor = SubtleBorder,
            modifier = Modifier.fillMaxWidth().height(6.dp)
        )
        val detail = when (progress.status) {
            ModelDownloadStatus.DOWNLOADING -> "${progress.downloadedMb.format("0.##")} MB${progress.totalMb?.let { " / ${it.format("0.##")} MB" } ?: ""}"
            ModelDownloadStatus.VERIFYING_EXTRACTING -> "Verifying & extracting…"
            ModelDownloadStatus.PAUSED -> "Paused (partial files kept for resume)"
            ModelDownloadStatus.ERROR -> "Error: ${progress.message}"
            ModelDownloadStatus.READY -> "Ready"
            else -> progress.message
        }
        Text(detail, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        when (progress.status) {
            ModelDownloadStatus.DOWNLOADING, ModelDownloadStatus.PAUSED -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { downloadManager.pause() }, modifier = Modifier.height(52.dp)) { Text("Pause") }
                    Button(onClick = { downloadManager.cancel() }, modifier = Modifier.height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White)) { Text("Cancel") }
                }
            }
            ModelDownloadStatus.ERROR -> {
                Button(onClick = { downloadManager.startDownloadMissingSlot(progress.slot) }, modifier = Modifier.height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))) { Text("Retry") }
            }
            else -> {}
        }
    }
}

private fun Double.format(digits: String): String {
    return java.text.DecimalFormat(digits).format(this)
}

private const val TUTOR_VOICE_GREETING = "¡Hola! Qué gusto practicar español contigo hoy. ¿Cómo te va?"

@Composable
private fun SpanishTutorVoiceCard() {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? SpanishAcceleratorApp }
    var engine by remember { mutableStateOf(SpanishVoicePreferences.engine(context)) }
    var tutorVoice by remember { mutableStateOf(SpanishVoicePreferences.voiceId(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val scope = rememberCoroutineScope()

    fun playPreview(file: File) {
        try {
            player?.release()
            val mp = MediaPlayer.create(context, Uri.fromFile(file)) ?: run {
                status = "Preview rendered, but playback was unavailable."
                return
            }
            player = mp
            mp.setOnCompletionListener { completed ->
                runCatching { completed.release() }
                if (player === completed) player = null
            }
            mp.setOnErrorListener { failed, _, _ ->
                runCatching { failed.release() }
                if (player === failed) player = null
                status = "Preview playback failed."
                true
            }
            mp.start()
        } catch (_: Throwable) {
            status = "Preview playback failed."
        }
    }

    fun chooseEngine(next: String) {
        engine = next
        SpanishVoicePreferences.setEngine(context, next)
        status = if (next == SpanishVoicePreferences.ENGINE_ANDROID) {
            "Android Natural Female Voice selected."
        } else {
            "Sherpa Kokoro / Piper voice selected."
        }
    }

    Surface(
        color = ElevatedCard,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Spanish Tutor Voice", style = MaterialTheme.typography.titleMedium, color = OffWhiteText, fontWeight = FontWeight.Bold)
            Text(
                "Choose the voice used by lessons, podcasts, and Converse. Only installed offline voices are used.",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )

            VoiceOptionRow(
                title = "Android Natural Female Voice",
                subtitle = "Clearest installed offline Spanish voice · warm pitch 1.05 · natural 0.95× rate",
                selected = engine == SpanishVoicePreferences.ENGINE_ANDROID,
                onClick = { chooseEngine(SpanishVoicePreferences.ENGINE_ANDROID) }
            )
            VoiceOptionRow(
                title = "Sherpa Kokoro / Piper Female Voice",
                subtitle = "Warm Spanish female speaker from the downloaded TTS bundle (ef_dora when available)",
                selected = engine == SpanishVoicePreferences.ENGINE_SHERPA,
                onClick = { chooseEngine(SpanishVoicePreferences.ENGINE_SHERPA) }
            )

            Text(
                "Tutor voice for Learn, Converse, and previews",
                color = OffWhiteText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
            VoiceOptionRow(
                title = "Female voice",
                subtitle = "Kokoro ef_dora when available, otherwise the best installed female Spanish voice",
                selected = tutorVoice == SpanishVoicePreferences.VOICE_FEMALE,
                onClick = {
                    tutorVoice = SpanishVoicePreferences.VOICE_FEMALE
                    SpanishVoicePreferences.setVoiceId(context, SpanishVoicePreferences.VOICE_FEMALE)
                    status = "Female tutor voice selected."
                }
            )
            VoiceOptionRow(
                title = "Male voice",
                subtitle = "Kokoro em_alex when available, otherwise the best installed male Spanish voice",
                selected = tutorVoice == SpanishVoicePreferences.VOICE_MALE,
                onClick = {
                    tutorVoice = SpanishVoicePreferences.VOICE_MALE
                    SpanishVoicePreferences.setVoiceId(context, SpanishVoicePreferences.VOICE_MALE)
                    status = "Male tutor voice selected."
                }
            )

            if (engine == SpanishVoicePreferences.ENGINE_ANDROID) {
                AndroidVoicePicker(preferredGender = tutorVoice)
            }

            Button(
                onClick = {
                    if (busy) return@Button
                    scope.launch {
                        busy = true
                        status = "Rendering voice preview…"
                        val output = File(context.cacheDir, "tutor_voice_preview.wav")
                        var rendered = false
                        try {
                            val selectedEngine = SpanishVoicePreferences.engine(context)
                            if (selectedEngine == SpanishVoicePreferences.ENGINE_SHERPA && app != null) {
                                val result = app.container.localAiRuntime.synthesizeSpeech(
                                    text = TUTOR_VOICE_GREETING,
                                    voiceId = SpanishVoicePreferences.voiceId(context),
                                    outputWavFile = output
                                )
                                rendered = result is AiResult.Success && output.isFile && output.length() > 0L
                            }
                            if (!rendered) {
                                rendered = synthesizeWithAndroidSystemTts(context, TUTOR_VOICE_GREETING, output)
                            }
                            if (rendered && output.isFile && output.length() > 0L) {
                                status = "Playing preview…"
                                playPreview(output)
                            } else {
                                status = "Could not render a preview. Check that an offline Spanish TTS voice is installed."
                            }
                        } catch (t: CancellationException) {
                            throw t
                        } catch (_: Throwable) {
                            status = "Could not render a preview. Check that an offline Spanish TTS voice is installed."
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF07130E))
            ) { Text(if (busy) "Preparing…" else "Test Voice", fontWeight = FontWeight.Bold) }

            status?.let {
                Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { runCatching { player?.release() } }
    }
}

@Composable
private fun VoiceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) EmeraldAccent.copy(alpha = 0.12f) else SurfaceContainerHigh,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) EmeraldAccent else OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (selected) "●" else "○", color = if (selected) EmeraldAccent else MutedText, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = if (selected) EmeraldAccent else OffWhiteText, style = MaterialTheme.typography.labelLarge)
                Text(subtitle, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Lists the offline Spanish voices installed for the Android TTS engine so the
 * learner can pick a different voice than the automatic "best" one.
 */
@Composable
private fun AndroidVoicePicker(preferredGender: String) {
    val context = LocalContext.current
    val engineHolder = remember { arrayOfNulls<android.speech.tts.TextToSpeech>(1) }
    var voices by remember { mutableStateOf<List<android.speech.tts.Voice>>(emptyList()) }
    var engineReady by remember { mutableStateOf(false) }
    var selectedName by remember { mutableStateOf(SpanishVoicePreferences.androidVoiceName(context)) }
    var status by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val tts = android.speech.tts.TextToSpeech(context.applicationContext) { initStatus ->
            if (initStatus == android.speech.tts.TextToSpeech.SUCCESS) {
                val engine = engineHolder[0]
                if (engine != null) {
                    voices = runCatching {
                        engine.voices.orEmpty()
                            .filter { voice ->
                                voice != null &&
                                    voice.locale.language.equals("es", ignoreCase = true) &&
                                    !voice.isNetworkConnectionRequired
                            }
                            .sortedByDescending { SpanishTtsVoiceSelector.scoreVoice(it, preferredGender) }
                    }.getOrDefault(emptyList())
                }
                engineReady = true
            } else {
                status = "Android TTS engine unavailable."
                engineReady = true
            }
        }
        engineHolder[0] = tts
        onDispose { runCatching { tts.shutdown() } }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Installed offline Spanish voices", color = OffWhiteText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        when {
            !engineReady -> Text("Scanning installed voices…", color = MutedText, style = MaterialTheme.typography.bodySmall)
            voices.isEmpty() -> Text(
                "No offline Spanish voices found. Install one in Android Settings → Text-to-speech, or use the Sherpa voice.",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
            else -> voices.take(6).forEach { voice ->
                val name = voice.name
                val isSelected = selectedName != null && name.equals(selectedName, ignoreCase = true)
                Surface(
                    color = if (isSelected) EmeraldAccent.copy(alpha = 0.12f) else SurfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, if (isSelected) EmeraldAccent else OutlineSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(name, color = if (isSelected) EmeraldAccent else OffWhiteText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${voice.locale} · quality ${voice.quality} · ${SpanishTtsVoiceSelector.describeVoice(voice)}",
                                color = MutedText,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                SpanishVoicePreferences.setAndroidVoiceName(context, name)
                                selectedName = name
                                status = "Using $name for Learn, Podcasts, and Converse."
                            },
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) { Text(if (isSelected) "Selected" else "Use") }
                    }
                }
            }
        }
        status?.let { Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun RamStatusCard(ram: RamStatus) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, SubtleBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Device RAM", style = MaterialTheme.typography.titleMedium, color = OffWhiteText)
            Text(
                "Total ${formatBytes(ram.totalMemoryBytes)} · Available ${formatBytes(ram.availableMemoryBytes)} · " +
                    (if (ram.lowMemory) "Low memory" else "OK"),
                color = if (ram.lowMemory) MaterialTheme.colorScheme.error else MutedText,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Low-RAM device: ${if (ram.isLowRamDevice) "yes" else "no"} · ABI arm64-v8a: ${if (ram.hasArm64V8a) "yes" else "no"} · " +
                    (if (ram.deviceIsPixel9ProXlTarget) "Pixel 9 Pro XL detected" else Build.MODEL.ifBlank { "Android device" }),
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Total RAM status for local 3B-4B LLM + Kokoro/Piper + Whisper/Parakeet + Silero VAD. Recommended total RAM: 16 GB.",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ModelDirectoriesCard(modelStorage: ModelStorageManager, firstSlot: ModelSlot?) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, SubtleBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Model directories", style = MaterialTheme.typography.titleMedium, color = OffWhiteText)
            val dirs = (listOf(
                modelStorage.appModelsDir.absolutePath,
                modelStorage.sharedDownloadModelsDir.absolutePath,
                modelStorage.sharedDownloadModelsFallbackDir.absolutePath
            ) + (firstSlot?.searchDirectories.orEmpty())).distinct()
            for (dir in dirs.take(4)) {
                Text(dir, style = MaterialTheme.typography.bodySmall, color = MutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ModelStorageCleanupPanel(
    modelStorage: ModelStorageManager,
    downloadManager: ModelDownloadManager,
    refreshTick: Int,
    onChanged: () -> Unit
) {
    var entries by remember { mutableStateOf<List<com.localspanish.accelerator.models.ModelStorageEntry>>(emptyList()) }
    var pendingDeletePath by remember { mutableStateOf<String?>(null) }
    var scanFailed by remember { mutableStateOf(false) }
    var pathsExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshTick) {
        try {
            entries = withContext(Dispatchers.IO) { modelStorage.listStorageEntries() }
            scanFailed = false
        } catch (t: CancellationException) {
            throw t
        } catch (_: Throwable) {
            entries = emptyList()
            scanFailed = true
        }
    }

    fun deletePath(path: String) {
        pendingDeletePath = null
        scope.launch {
            try {
                if (downloadManager.deleteStorageEntry(path)) {
                    entries = entries.filterNot {
                        it.path == path || it.path.startsWith(path + File.separator)
                    }
                    onChanged()
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                // ModelDownloadManager records diagnostics; never crash Settings.
                scanFailed = true
            }
        }
    }

    val totalUsedBytes = entries.filterNot { it.isDirectory }.sumOf { it.sizeBytes }
    val visibleEntries = entries.filterNot { it.isDirectory && it.sizeBytes <= 0L }

    Card(colors = CardDefaults.cardColors(containerColor = ElevatedCard), shape = RoundedCornerShape(18.dp), border = BorderStroke(1.dp, OutlineSubtle), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Model Storage & Cleanup", style = MaterialTheme.typography.titleMedium, color = OffWhiteText, fontWeight = FontWeight.Bold)
            Text("Total used: ${formatBytes(totalUsedBytes)}", color = EmeraldAccent, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("Delete unused models to free space. The active native runtime resets safely after removal.", color = MutedText, style = MaterialTheme.typography.bodySmall)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { pathsExpanded = !pathsExpanded }
            ) {
                Text(
                    "Storage folders",
                    color = if (pathsExpanded) EmeraldAccent else TextSecondary,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(if (pathsExpanded) "hide" else "show", color = MutedText, style = MaterialTheme.typography.bodySmall)
            }
            if (pathsExpanded) {
                Text("External app models: ${modelStorage.appModelsDir.absolutePath}", color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Shared downloads: /sdcard/Download/spanish_ai_models/", color = MutedText, style = MaterialTheme.typography.bodySmall)
                for (dir in modelStorage.modelStorageDirectoryPaths()) {
                    Text(dir, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (scanFailed) Text("Storage scan failed; retry. Diagnostics saved.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (visibleEntries.isEmpty()) Text("No downloaded model files yet.", color = MutedText, style = MaterialTheme.typography.bodySmall)

            visibleEntries.forEach { entry ->
                HorizontalDivider(color = SubtleBorder)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            formatBytes(entry.sizeBytes) + if (entry.isDirectory) " · folder" else "",
                            color = MutedText,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Button(
                        onClick = { pendingDeletePath = entry.path },
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White)
                    ) { Text("Delete") }
                }
            }
        }
    }

    val pendingPath = pendingDeletePath
    if (pendingPath != null) {
        val pendingName = pendingPath.substringAfterLast('\\').substringAfterLast('/').ifBlank { pendingPath }
        AlertDialog(
            onDismissRequest = { pendingDeletePath = null },
            title = { Text("Delete downloaded model?") },
            text = { Text("Permanently delete `$pendingName`?\n\n$pendingPath\n\nThis reclaims space. Active native runtime will reset; missing LLM/TTS/ASR/VAD components can be re-downloaded.") },
            confirmButton = {
                Button(onClick = { deletePath(pendingPath) }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White)) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { pendingDeletePath = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun LlmModelPresetPicker(
    downloadManager: ModelDownloadManager,
    onModelsChanged: () -> Unit = {}
) {
    var selected by remember { mutableStateOf(downloadManager.currentLlmPreset()) }
    var revision by remember { mutableStateOf(0) }
    var pendingDelete by remember { mutableStateOf<LlmModelPreset?>(null) }
    val scope = rememberCoroutineScope()
    val currentPreset = downloadManager.currentLlmPreset()
    LaunchedEffect(currentPreset) { selected = currentPreset }

    fun choose(preset: LlmModelPreset) { selected = preset }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text("Model speed + size", color = OffWhiteText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        LlmModelPreset.entries.forEach { preset ->
            val downloaded = remember(preset, revision) { downloadManager.isLlmPresetDownloaded(preset) }
            val active = selected == preset && downloaded
            val installedSize = if (downloaded) {
                remember(preset, revision) { downloadManager.installedLlmPresetSizeBytes(preset) }
            } else {
                preset.source.expectedBytes ?: 0L
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (active) AmberAccent.copy(alpha = 0.12f) else ElevatedCard,
                border = BorderStroke(if (active) 2.dp else 1.dp, if (active) AmberAccent else OutlineSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            preset.title,
                            color = if (active) AmberAccent else OffWhiteText,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (active) {
                            Surface(color = AmberAccent.copy(alpha = 0.2f), shape = RoundedCornerShape(999.dp)) {
                                Text("ACTIVE", color = AmberAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                            }
                        }
                    }
                    Text(preset.description, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (downloaded) "${formatBytes(installedSize)} on disk" else "Download ${formatDecimalSize(installedSize)}",
                        color = if (downloaded) EmeraldAccent else MutedText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                choose(preset)
                                if (downloaded) downloadManager.setLlmPreset(preset) else downloadManager.downloadAndSwitchLlmPreset(preset)
                            },
                            modifier = Modifier.weight(1f).height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (downloaded) EmeraldAccent else AmberAccent,
                                contentColor = Color(0xFF111111)
                            )
                        ) {
                            Text(
                                when {
                                    active -> "Active"
                                    downloaded -> "Switch Active"
                                    else -> "Download & Switch"
                                },
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        if (downloaded) {
                            OutlinedButton(
                                onClick = { pendingDelete = preset },
                                modifier = Modifier.height(50.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) { Text("Delete", fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }
        }
    }

    val presetToDelete = pendingDelete
    if (presetToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete ${presetToDelete.title}?") },
            text = {
                Text(
                    "This permanently removes ${presetToDelete.source.targetFileName} (${formatBytes(downloadManager.installedLlmPresetSizeBytes(presetToDelete))}) including any partial download. " +
                        "If it is active, another downloaded model is selected automatically; otherwise the LLM stays unavailable until you download one."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            try {
                                if (downloadManager.deleteLlmPreset(presetToDelete.id)) {
                                    revision += 1
                                    selected = downloadManager.currentLlmPreset()
                                    onModelsChanged()
                                }
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: Throwable) {
                                // Diagnostics are recorded by ModelDownloadManager.
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ModelSlotCard(
    slot: ModelSlot,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    download: () -> Unit,
    downloadManager: ModelDownloadManager
) {
    val ready = slot.ready
    val readyColor = if (ready) EmeraldAccent else AmberAccent
    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(if (ready) 2.dp else 1.dp, if (ready) EmeraldAccent.copy(alpha = 0.55f) else OutlineSubtle),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                // Friendly checklist card; raw paths hidden in Developer Diagnostics.
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(if (ready) EmeraldAccent.copy(alpha = 0.16f) else AmberAccent.copy(alpha = 0.16f), RoundedCornerShape(999.dp)),
                    contentAlignment = Alignment.Center
                ) { Text(if (ready) "✓" else "!", color = readyColor, fontWeight = FontWeight.Bold) }
                Column(Modifier.weight(1f)) {
                    Text(friendlyTitle(slot.kind), style = MaterialTheme.typography.titleMedium, color = OffWhiteText)
                    Text(friendlySubtitle(slot.kind), style = MaterialTheme.typography.bodySmall, color = MutedText)
                }
                Spacer(Modifier.width(8.dp))
                Text(if (ready) "Ready" else "Missing", color = readyColor, fontWeight = FontWeight.SemiBold)
            }

            if (slot.kind == ModelKind.LLM) LlmModelPresetPicker(downloadManager)

            if (slot.kind == ModelKind.TTS) {
                Button(
                    onClick = { downloadManager.startDownloadPiperTts() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF07130E))
                ) { Text("Piper Spanish · Faster + Smaller") }
                Button(
                    onClick = { downloadManager.retryNativeSherpaTts() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                ) { Text("Retry Native Sherpa TTS") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (!ready) {
                    Button(
                        onClick = download,
                        modifier = Modifier.weight(1.2f).height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                    ) { Text("Download") }
                }
                Button(
                    onClick = onPickFile,
                    modifier = Modifier.weight(1f).height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                ) { Text("Pick File") }
                OutlinedButton(
                    onClick = onPickFolder,
                    modifier = Modifier.weight(1f).height(52.dp),
                    border = BorderStroke(1.dp, SubtleBorder)
                ) { Text("Pick Folder") }
            }
            Text(
                "Picked content is copied to app model storage. Shared folder: Download/spanish_ai_models/.",
                style = MaterialTheme.typography.bodySmall,
                color = MutedText
            )
        }
    }
}

@Composable
fun ModelsReadyScreen(onOpenModelSetup: () -> Unit) {
    Surface(color = OledCanvas, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("All offline models are ready.", color = OffWhiteText, style = MaterialTheme.typography.headlineSmall)
                Text("Step 1 and Step 2 foundation is ready.", color = MutedText, style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = onOpenModelSetup,
                    modifier = Modifier.height(54.dp).fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                ) { Text("Open Model Setup") }
            }
        }
    }
}

private fun openAllFilesAccessSettings(context: android.content.Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val packageUri = Uri.parse("package:${context.packageName}")
    try {
        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri))
    } catch (_: Exception) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}

private fun formatDecimalSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return when {
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
        else -> formatBytes(bytes)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    return when {
        bytes >= gib -> String.format(java.util.Locale.US, "%.1f GB", bytes / gib)
        bytes >= mib -> String.format(java.util.Locale.US, "%.0f MB", bytes / mib)
        bytes >= kib -> String.format(java.util.Locale.US, "%.0f KB", bytes / kib)
        else -> "$bytes B"
    }
}

internal fun friendlyTitle(kind: ModelKind): String = when (kind) {
    ModelKind.LLM -> "AI Conversation Brain"
    ModelKind.TTS -> "Spanish Native Voices"
    ModelKind.ASR -> "Speech Recognition"
    ModelKind.VAD -> "Speech Pause Detection"
}

internal fun friendlySubtitle(kind: ModelKind): String = when (kind) {
    ModelKind.LLM -> "Runs your lessons, podcasts, and tutor replies privately on-device."
    ModelKind.TTS -> "Male + female Spanish voices for drills, podcasts, and corrections."
    ModelKind.ASR -> "Hears your pronunciation, shadowing, and spoken replies."
    ModelKind.VAD -> "Knows when you start + stop speaking."
}
