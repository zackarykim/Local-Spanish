package com.localspanish.accelerator.ui.podcasts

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.domain.lesson.SpanishTokenization
import com.localspanish.accelerator.domain.lesson.SpanishWordToken
import com.localspanish.accelerator.models.ModelKind
import com.localspanish.accelerator.podcasts.PodcastPlayerController
import com.localspanish.accelerator.podcasts.RenderedPodcastSegment
import com.localspanish.accelerator.podcasts.WordLookup
import com.localspanish.accelerator.podcasts.activeSegmentIndex
import com.localspanish.accelerator.podcasts.decodePodcastSegments
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OledCanvas
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.SubtleBorder
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.AccentPrimaryLip
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.ui.setup.ModelRequiredPrompt
import com.localspanish.accelerator.work.SentenceBufferScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.DateFormat
import java.util.Date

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

    val playerController = remember { PodcastPlayerController(context.applicationContext) }
    var controllerReady by remember { mutableStateOf(false) }
    var currentEpisodeId by remember { mutableStateOf<Long?>(null) }
    var playbackPositionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }

    var generating by remember { mutableStateOf(false) }
    var topicText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Generate a 2.5-3.5 minute offline episode from your recently learned words.") }
    var playerExpanded by remember { mutableStateOf(false) }
    var showGeneratorSheet by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PodcastEpisodeEntity?>(null) }

    var selectedWord by remember { mutableStateOf<String?>(null) }
    var selectedWordLookup by remember { mutableStateOf<WordLookup?>(null) }
    var lookupBusy by remember { mutableStateOf(false) }
    var addingToDrills by remember { mutableStateOf(false) }
    var sheetVisible by remember { mutableStateOf(false) }
    var missingModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelCheckCompleted by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) playerController.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerController.close()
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
        modelCheckCompleted = true
        if (missingKinds.isEmpty()) viewModel.launch { viewModel.checkAutoGenerate() }

        val connected = runCatching { playerController.connect() }.getOrNull()
        if (connected != null) {
            controllerReady = true
            connected.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    durationMs = playerController.durationMs()
                }
                override fun onEvents(player: Player, events: Player.Events) {
                    playing = player.isPlaying
                    durationMs = player.duration.coerceAtLeast(0L)
                }
            })
        }
    }

    LaunchedEffect(controllerReady, currentEpisodeId) {
        while (isActive) {
            if (controllerReady) {
                playbackPositionMs = playerController.currentPositionMs()
                durationMs = playerController.durationMs().coerceAtLeast(0L)
                playing = playerController.isPlaying()
            }
            delay(100)
        }
    }

    val currentEpisode = episodes.firstOrNull { it.id == currentEpisodeId }
    val renderedSegments = remember(currentEpisode?.segmentsJson) {
        decodePodcastSegments(currentEpisode?.segmentsJson.orEmpty())
    }
    val activeIndex = activeSegmentIndex(renderedSegments, playbackPositionMs)
    val transcriptListState = rememberLazyListState()

    LaunchedEffect(activeIndex, currentEpisodeId) {
        if (activeIndex >= 0) runCatching { transcriptListState.animateScrollToItem(activeIndex) }
    }

    fun playEpisode(episode: PodcastEpisodeEntity) {
        currentEpisodeId = episode.id
        playerExpanded = true
        viewModel.launch {
            val ok = playerController.playEpisode(episode)
            message = if (ok) "Playing “${episode.title}” locally." else "Audio file missing for “${episode.title}”."
        }
    }

    fun closePlayer() {
        playerController.pause()
        playerExpanded = false
    }

    fun confirmDeleteEpisode() {
        val episode = pendingDelete ?: return
        pendingDelete = null
        viewModel.launch {
            val deleted = viewModel.deleteEpisode(episode.id)
            if (deleted) {
                if (currentEpisodeId == episode.id) {
                    playerController.pause()
                    playerExpanded = false
                    currentEpisodeId = null
                }
                message = "Deleted “${episode.title}”."
            } else {
                message = "Could not delete “${episode.title}”."
            }
        }
    }

    fun startGeneration() {
        if (generating) return
        viewModel.launch {
            generating = true
            message = "Generating + rendering locally…"
            try {
                val episode = viewModel.generateEpisode(topicText.trim().takeIf { it.isNotEmpty() })
                if (episode != null) {
                    message = "Episode ready."
                    showGeneratorSheet = false
                    playEpisode(episode)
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

    fun onWordTap(word: SpanishWordToken) {
        val cleaned = word.text.trim().trim('¿', '¡', '?', '!', '.', ',', ';', ':', '"', '\'')
        if (cleaned.isEmpty()) return
        selectedWord = cleaned
        selectedWordLookup = null
        lookupBusy = true
        sheetVisible = true
        playerController.pause()
        viewModel.launch {
            try {
                selectedWordLookup = viewModel.lookupWord(cleaned)
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                message = "Word lookup failed: ${t.message}"
                selectedWordLookup = null
            } finally {
                lookupBusy = false
            }
        }
    }

    if (modelCheckCompleted && missingModels.isNotEmpty()) {
        ModelRequiredPrompt(
            title = "Podcasts need local models",
            missingModels = missingModels,
            onOpenSettings = onOpenSettings
        )
        return
    }

    Surface(color = OledCanvas, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            val playingEpisode = currentEpisode
            if (playerExpanded && playingEpisode != null && renderedSegments.isNotEmpty()) {
                PodcastPlayerPanel(
                    episode = playingEpisode,
                    segments = renderedSegments,
                    activeIndex = activeIndex,
                    positionMs = playbackPositionMs,
                    durationMs = durationMs.takeIf { it > 0 } ?: playingEpisode.durationMs,
                    playing = playing,
                    speed = playbackSpeed,
                    listState = transcriptListState,
                    onTogglePlayPause = { playerController.togglePlayPause() },
                    onSeekBackward = { playerController.seekBy(-10_000L) },
                    onSeekForward = { playerController.seekBy(10_000L) },
                    onSpeed = { newSpeed ->
                        playbackSpeed = newSpeed
                        playerController.setPlaybackSpeed(newSpeed)
                    },
                    onWordTap = ::onWordTap,
                    onClose = ::closePlayer,
                    onDelete = { pendingDelete = playingEpisode },
                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)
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
                        Text(
                            "Your episodes",
                            color = OffWhiteText,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (episodes.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { showGeneratorSheet = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                                border = BorderStroke(1.dp, AmberAccent),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = AmberAccent)
                            ) { Text("+ New Episode", fontWeight = FontWeight.SemiBold, maxLines = 1) }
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
                            "No episodes yet. Generate one, or wait for auto-generation after 10+ words advance.",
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
                                EpisodeCard(
                                    episode = episode,
                                    selected = episode.id == currentEpisodeId,
                                    onPlay = { playEpisode(episode) },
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
                Text("New episode", color = OffWhiteText, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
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
            title = { Text("Delete episode?") },
            text = {
                Text("“${episode.title}” and its local audio file will be removed from this device.")
            },
            confirmButton = {
                Button(
                    onClick = { confirmDeleteEpisode() },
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
            onDismissRequest = { sheetVisible = false; playerController.play() },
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
                "Create an episode",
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
                label = { Text("Optional topic") },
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
                        progress ?: "Creating your episode…",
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
            ) { Text(if (generating) "Creating…" else "+ Generate Episode", fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun EpisodeCard(episode: PodcastEpisodeEntity, selected: Boolean, onPlay: () -> Unit, onDelete: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = if (selected) SurfaceContainerHigh else SurfaceContainerLow),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) AmberAccent else OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(
                        episode.title,
                        color = OffWhiteText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Text(
                            "i+1 ${episode.knownRatioPercent}% known",
                            color = EmeraldAccent,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                .background(EmeraldAccent.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                        )
                        Text(episode.topicTag, color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp))
                    }
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = onPlay, modifier = Modifier.heightIn(min = 48.dp)) { Text("Play") }
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.heightIn(min = 38.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Delete", style = MaterialTheme.typography.labelMedium) }
                }
            }
            Text(
                "${formatDuration(episode.durationMs)} · i+1 ${episode.knownRatioPercent}% · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(episode.createdAt))}",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastPlayerPanel(
    episode: PodcastEpisodeEntity,
    segments: List<RenderedPodcastSegment>,
    activeIndex: Int,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    speed: Float,
    listState: LazyListState,
    onTogglePlayPause: () -> Unit,
    onSeekBackward: () -> Unit,
    onSeekForward: () -> Unit,
    onSpeed: (Float) -> Unit,
    onWordTap: (SpanishWordToken) -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = SurfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(2.dp, OutlineSubtle),
        shadowElevation = 10.dp,
        modifier = modifier
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("‹ Episodes", maxLines = 1)
                }
                Text(
                    episode.title,
                    color = OffWhiteText,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete", maxLines = 1) }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 4.dp)
            ) {
                items(segments.size) { index ->
                    val segment = segments[index]
                    val active = index == activeIndex
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (active) SurfaceContainerHigh else SurfaceContainerLow, RoundedCornerShape(12.dp))
                            .border(if (active) 1.dp else 0.dp, if (active) AccentSecondary.copy(alpha = 0.45f) else OutlineSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TappableWordSentence(
                            text = segment.spanishText,
                            active = active,
                            onWordTap = onWordTap
                        )
                        Text(segment.englishText, color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(formatDuration(positionMs), color = MutedText, style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f).height(6.dp).background(OutlineSubtle, RoundedCornerShape(999.dp))) {
                    val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxWidth(progress).height(6.dp).background(AmberAccent, RoundedCornerShape(999.dp)))
                }
                Text(formatDuration(durationMs), color = MutedText, style = MaterialTheme.typography.bodySmall)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onSeekBackward, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("-10s") }
                Button(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.weight(1.3f).heightIn(min = 54.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
                ) { Text(if (playing) "Pause" else "Play") }
                OutlinedButton(onClick = onSeekForward, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("+10s") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(0.8f, 1.0f, 1.2f).forEach { option ->
                    Button(
                        onClick = { onSpeed(option) },
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (kotlin.math.abs(speed - option) < 0.01f) AmberAccent else ElevatedCard,
                            contentColor = if (kotlin.math.abs(speed - option) < 0.01f) Color(0xFF111111) else OffWhiteText
                        )
                    ) { Text("${option}x") }
                }
            }
        }
    }
}

@Composable
fun TappableWordSentence(
    text: String,
    active: Boolean = false,
    onWordTap: (SpanishWordToken) -> Unit
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val tokens = remember(text) { SpanishTokenization.wordTokens(text) }
        tokens.forEach { token ->
            Text(
                text = token.text,
                color = if (active) OffWhiteText else MutedText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .clickable { onWordTap(token) }
                    .padding(horizontal = 1.dp, vertical = 2.dp)
            )
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
