package com.localspanish.accelerator.ui.podcasts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.models.ModelKind
import com.localspanish.accelerator.podcasts.WordLookup
import com.localspanish.accelerator.speech.SentenceAudioPlayer
import com.localspanish.accelerator.speech.SpanishVoicePreferences
import com.localspanish.accelerator.ui.setup.ModelRequiredPrompt
import com.localspanish.accelerator.ui.theme.AccentPrimaryLip
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OledCanvas
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SubtleBorder
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.work.SentenceBufferScheduler
import kotlinx.coroutines.CancellationException
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PodcastScreen(onOpenSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as SpanishAcceleratorApp

    val viewModel: PodcastViewModel = viewModel(
        factory = PodcastViewModelFactory(app, app.container.localAiRuntime) {
            SentenceBufferScheduler.enqueueOneShot(app)
        }
    )
    val episodes by viewModel.episodes.collectAsState()
    val viewModelError by viewModel.errorMessage.collectAsState()
    val generationProgress by viewModel.generationProgress.collectAsState()

    val progressStore = remember { StoryProgressStore(context) }
    var completionRevision by remember { mutableStateOf(0) }
    var openEpisodeId by remember { mutableStateOf<Long?>(null) }
    var pendingDelete by remember { mutableStateOf<PodcastEpisodeEntity?>(null) }
    var showGeneratorSheet by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var topicText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Create a story episode from your saved words.") }
    var missingModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelCheckCompleted by remember { mutableStateOf(false) }

    // Word lookup sheet
    var selectedWord by remember { mutableStateOf<String?>(null) }
    var selectedWordLookup by remember { mutableStateOf<WordLookup?>(null) }
    var lookupBusy by remember { mutableStateOf(false) }
    var addingToDrills by remember { mutableStateOf(false) }
    var sheetVisible by remember { mutableStateOf(false) }

    val storyAudioPlayer = remember {
        SentenceAudioPlayer(appContext = context.applicationContext)
    }
    DisposableEffect(Unit) {
        onDispose { storyAudioPlayer.close() }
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
        modelCheckCompleted = true
    }

    fun speakLine(text: String, role: String, onDone: () -> Unit) {
        if (text.isBlank()) { onDone(); return }
        storyAudioPlayer.stop()
        viewModel.launch {
            try {
                val voiceId = when (role) {
                    "speaker_b" -> SpanishVoicePreferences.VOICE_MALE
                    "narrator" -> SpanishVoicePreferences.voiceId(context)
                    else -> SpanishVoicePreferences.VOICE_FEMALE
                }
                val dir = context.cacheDir.resolve("story_audio").apply { mkdirs() }
                val output = File(dir, "line_${System.currentTimeMillis()}.wav")
                val result = app.container.localAiRuntime.synthesizeSpeech(text, voiceId, output)
                if (result is AiResult.Success && output.isFile && output.length() > 0L) {
                    storyAudioPlayer.play(
                        filePath = output.absolutePath,
                        onCompletion = { runCatching { output.delete() }; onDone() },
                        onError = { runCatching { output.delete() }; onDone() }
                    )
                } else {
                    runCatching { output.delete() }
                    onDone()
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                onDone()
            }
        }
    }

    fun onWordTap(word: String) {
        val cleaned = word.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'')
        if (cleaned.isEmpty()) return
        selectedWord = cleaned
        selectedWordLookup = null
        lookupBusy = true
        sheetVisible = true
        storyAudioPlayer.stop()
        viewModel.launch {
            try {
                selectedWordLookup = viewModel.lookupWord(cleaned)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                message = "Word lookup failed: ${t.message}"
                selectedWordLookup = null
            } finally {
                lookupBusy = false
            }
        }
    }

    fun startGeneration() {
        if (generating) return
        viewModel.launch {
            generating = true
            message = "Writing your story…"
            try {
                val episode = viewModel.generateEpisode(topicText.trim().takeIf { it.isNotEmpty() })
                if (episode != null) {
                    message = "Story ready."
                    showGeneratorSheet = false
                    openEpisodeId = episode.id
                } else {
                    message = "Generation failed."
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                message = "Generation failed."
                viewModel.reportGenerationError(t)
            } finally {
                generating = false
            }
        }
    }

    if (modelCheckCompleted && missingModels.isNotEmpty()) {
        ModelRequiredPrompt(
            title = "Stories need local models",
            missingModels = missingModels,
            onOpenSettings = onOpenSettings
        )
        return
    }

    val openEpisode = episodes.firstOrNull { it.id == openEpisodeId }

    Surface(color = OledCanvas, modifier = Modifier.fillMaxSize()) {
        if (openEpisode != null) {
            val turns = remember(openEpisode.segmentsJson) { decodeStoryTurns(openEpisode.segmentsJson) }
            StoryPlayerScreen(
                title = openEpisode.title,
                turns = turns,
                alreadyCompleted = remember(openEpisode.id, completionRevision) { progressStore.isCompleted(openEpisode.id) },
                onClose = {
                    storyAudioPlayer.stop()
                    openEpisodeId = null
                },
                onSpeak = { text, role, onDone -> speakLine(text, role, onDone) },
                lookupWord = { word -> viewModel.lookupWord(word) },
                onComplete = {
                    progressStore.markCompleted(openEpisode.id)
                    completionRevision += 1
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Your stories", color = OffWhiteText, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Interactive Spanish stories - tap a word to translate it.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                    Surface(
                        onClick = { showGeneratorSheet = true },
                        shape = RoundedCornerShape(999.dp),
                        color = EmeraldAccent,
                        contentColor = Color(0xFF07130E),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            "+ New Story",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            maxLines = 1
                        )
                    }
                }

                if (episodes.isEmpty()) {
                    EpisodeGeneratorForm(
                        topicText = topicText,
                        onTopicChange = { topicText = it },
                        generating = generating,
                        progress = generationProgress,
                        onGenerate = ::startGeneration
                    )
                    Text(
                        "No stories yet. Pick a topic above and create your first episode.",
                        color = MutedText,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 8.dp)
                    ) {
                        items(episodes, key = { it.id }) { episode ->
                            EpisodeRow(
                                episode = episode,
                                completed = remember(episode.id, completionRevision) { progressStore.isCompleted(episode.id) },
                                onOpen = { openEpisodeId = episode.id },
                                onDelete = { pendingDelete = episode }
                            )
                        }
                    }
                }

                val shownError = viewModelError ?: message
                if (shownError.isNotBlank()) {
                    Text(
                        shownError,
                        color = if (viewModelError != null) MaterialTheme.colorScheme.error else MutedText,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (viewModelError != null) {
                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 44.dp)) {
                        Text("Open Settings")
                    }
                }
            }
        }
    }

    if (showGeneratorSheet) {
        ModalBottomSheet(
            onDismissRequest = { if (!generating) showGeneratorSheet = false },
            containerColor = ElevatedCard,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("New story episode", color = OffWhiteText, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                EpisodeGeneratorForm(
                    topicText = topicText,
                    onTopicChange = { topicText = it },
                    generating = generating,
                    progress = generationProgress,
                    onGenerate = ::startGeneration
                )
            }
        }
    }

    pendingDelete?.let { episode ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete story?") },
            text = { Text("“${episode.title}” and its cached audio will be removed from this device.") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        viewModel.launch {
                            val deleted = viewModel.deleteEpisode(episode.id)
                            if (deleted) {
                                if (openEpisodeId == episode.id) openEpisodeId = null
                                message = "Deleted “${episode.title}”."
                            } else {
                                message = "Could not delete “${episode.title}”."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    if (sheetVisible) {
        val word = selectedWord.orEmpty()
        ModalBottomSheet(
            onDismissRequest = { sheetVisible = false },
            containerColor = ElevatedCard,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(word, color = OffWhiteText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val lookup = selectedWordLookup
                if (lookupBusy) {
                    CircularProgressIndicator(color = AmberAccent)
                } else if (lookup != null) {
                    if (lookup.spanish.isNotBlank() && !lookup.spanish.equals(word, ignoreCase = true)) {
                        Text(lookup.spanish, color = EmeraldAccent, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(lookup.english, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
                    if (lookup.frequencyRank != null) Text("Frequency rank #${lookup.frequencyRank}", color = AmberAccent, style = MaterialTheme.typography.bodySmall)
                    if (lookup.exampleSpanish.isNotBlank()) {
                        HorizontalDivider(color = SubtleBorder)
                        Text(lookup.exampleSpanish, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
                        Text(lookup.exampleEnglish, color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(
                    onClick = {
                        if (!addingToDrills) viewModel.launch {
                            addingToDrills = true
                            try {
                                val added = viewModel.addWordToDrills(word)
                                message = if (added != null) "Added “${added.spanish}” to drills." else "Could not add word."
                                sheetVisible = false
                            } finally {
                                addingToDrills = false
                            }
                        }
                    },
                    enabled = !addingToDrills && !lookupBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF07130E))
                ) { Text(if (addingToDrills) "Adding…" else "+ Add to Drills") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodeGeneratorForm(
    topicText: String,
    onTopicChange: (String) -> Unit,
    generating: Boolean,
    progress: String?,
    onGenerate: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(2.dp, OutlineSubtle),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Create a story episode",
                color = OffWhiteText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                listOf("Everyday Life", "Travel", "Food", "Quick Story").forEach { scenario ->
                    val selected = topicText.equals(scenario, ignoreCase = true)
                    Surface(
                        onClick = { onTopicChange(scenario) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) AccentSecondary else ElevatedCard,
                        contentColor = if (selected) Color(0xFF07130E) else OffWhiteText,
                        border = BorderStroke(1.dp, if (selected) AccentSecondary else OutlineSubtle),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            scenario,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            maxLines = 1
                        )
                    }
                }
            }
            OutlinedTextField(
                value = topicText,
                onValueChange = onTopicChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Optional custom topic") },
                singleLine = true
            )
            if (generating) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    CircularProgressIndicator(color = AmberAccent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        progress ?: "Creating your story…",
                        color = MutedText,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            TactileButton(
                onClick = onGenerate,
                enabled = !generating,
                accent = AmberAccent,
                accentLip = AccentPrimaryLip,
                contentColor = Color(0xFF111111),
                minHeight = 52.dp,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (generating) "Creating…" else "+ New Story Episode", fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: PodcastEpisodeEntity,
    completed: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val lineCount = remember(episode.segmentsJson) { decodeStoryTurns(episode.segmentsJson).size }
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        episode.title,
                        color = OffWhiteText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(color = EmeraldAccent.copy(alpha = 0.14f), shape = RoundedCornerShape(999.dp)) {
                            Text(
                                "i+1 ${episode.knownRatioPercent}% known",
                                color = EmeraldAccent,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Surface(color = SurfaceContainerHigh, shape = RoundedCornerShape(999.dp)) {
                            Text(
                                episode.topicTag.ifBlank { "story" },
                                color = MutedText,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        if (completed) {
                            Surface(color = AmberAccent.copy(alpha = 0.16f), shape = RoundedCornerShape(999.dp)) {
                                Text("✓ +10 XP", color = AmberAccent, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                    }
                }
                Surface(
                    onClick = onDelete,
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("🗑", fontSize = 17.sp)
                    }
                }
            }
            Text(
                "$lineCount lines · ${formatDuration(episode.durationMs)} · saved ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(episode.createdAt))}",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
            TactileButton(
                onClick = onOpen,
                accent = AccentSecondary,
                accentLip = com.localspanish.accelerator.ui.theme.AccentSecondaryLip,
                contentColor = Color(0xFF07130E),
                minHeight = 46.dp,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Read story", fontWeight = FontWeight.Bold) }
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
