package com.localspanish.accelerator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.data.db.DailyMetricsEntity
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.data.repository.MistakeReviewRepository
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.lesson.DailyStreakCalculator
import com.localspanish.accelerator.speech.AudioFocusCoordinator
import com.localspanish.accelerator.speech.SentenceAudioPlayer
import com.localspanish.accelerator.ui.MistakeReviewSheet
import com.localspanish.accelerator.ui.converse.ConverseScreen
import com.localspanish.accelerator.ui.learn.LearnScreen
import com.localspanish.accelerator.ui.podcasts.PodcastScreen
import com.localspanish.accelerator.ui.setup.SettingsScreen
import com.localspanish.accelerator.ui.theme.AccentPrimary
import com.localspanish.accelerator.ui.theme.AccentPrimaryGlow
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.CanvasBackground
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.TabularNumbers
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.TextPrimary
import com.localspanish.accelerator.ui.theme.TextSecondary
import com.localspanish.accelerator.ui.theme.ThumbZoneMinHeight
import com.localspanish.accelerator.updates.UpdateAvailableDialog
import com.localspanish.accelerator.updates.UpdateCheckResult
import com.localspanish.accelerator.updates.UpdateChecker
import com.localspanish.accelerator.updates.UpdateInfo
import com.localspanish.accelerator.work.SentenceBufferScheduler
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

enum class SpanishTab(val title: String, val icon: String) {
    LEARN("Learn", "5′"),
    PODCASTS("Podcasts", "🎧"),
    CONVERSE("Converse", "💬"),
    SETTINGS("Settings", "⚙️")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpanishAcceleratorRoot() {
    val context = LocalContext.current
    val app = context.applicationContext as SpanishAcceleratorApp
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableStateOf(SpanishTab.LEARN) }
    var showMistakeReview by remember { mutableStateOf(false) }

    val db = app.container.database
    val mistakes: List<MistakeLogEntity> by db.mistakeLogDao().observeAll().collectAsState(initial = emptyList())
    val masteredCount by db.wordDao().observeMasteredCount().collectAsState(initial = 0)
    val recentMetrics by db.dailyMetricsDao().observeRecent(120).collectAsState(initial = emptyList())
    val modelDownloadState by app.container.modelDownloadManager.state.collectAsState()
    var localAiReady by remember { mutableStateOf(false) }

    val mistakeReviewRepository = remember { MistakeReviewRepository(db, app.container.localAiRuntime) }
    val mistakeAudioPlayer = remember { SentenceAudioPlayer() }
    DisposableEffect(Unit) { onDispose { mistakeAudioPlayer.close() } }

    // GitHub update check: silent when offline, a prompt when a newer release exists.
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        val current = UpdateChecker.currentVersionName(context)
        when (val result = UpdateChecker.checkForUpdate(current)) {
            is UpdateCheckResult.UpdateAvailable -> availableUpdate = result.info
            else -> Unit
        }
    }

    LaunchedEffect(modelDownloadState.scanRevision, selectedTab) {
        localAiReady = runCatching { app.container.modelStorageManager.allModelsReady() }.getOrDefault(false)
    }

    val unresolvedCount = mistakes.count { !it.resolved }
    val streak = DailyStreakCalculator.currentStreak(recentMetrics, LocalDate.now().toString())

    Scaffold(
        containerColor = CanvasBackground,
        topBar = {
            SpanishHeader(
                dailyStreak = streak,
                wordsMastered = masteredCount,
                unresolvedMistakes = unresolvedCount,
                localAiReady = localAiReady,
                onOpenMistakes = { showMistakeReview = true },
                onOpenSettings = { selectedTab = SpanishTab.SETTINGS }
            )
        },
        bottomBar = {
            SpanishBottomNav(
                selectedTab = selectedTab,
                onTabSelected = { tab ->
                    if (selectedTab != tab) {
                        selectedTab = tab
                        AudioFocusCoordinator.pausePodcasts()
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(Modifier.padding(innerPadding)) {
            when (selectedTab) {
                SpanishTab.LEARN -> LearnScreen(
                    onOpenMistakes = { showMistakeReview = true },
                    onOpenSettings = { selectedTab = SpanishTab.SETTINGS }
                )
                SpanishTab.PODCASTS -> PodcastScreen(onOpenSettings = { selectedTab = SpanishTab.SETTINGS })
                SpanishTab.CONVERSE -> ConverseScreen(
                    onOpenMistakeReview = { showMistakeReview = true },
                    onSpeakingOrListening = { AudioFocusCoordinator.pausePodcasts() },
                    onOpenSettings = { selectedTab = SpanishTab.SETTINGS }
                )
                SpanishTab.SETTINGS -> SettingsScreen(onContinue = { selectedTab = SpanishTab.LEARN })
            }
        }
    }

    if (showMistakeReview) {
        MistakeReviewSheet(
            mistakes = mistakes,
            onDismiss = { showMistakeReview = false },
            onPlayNativeAudio = { mistake ->
                val corrected = mistake.correctedSpanishText.ifBlank { mistake.userSpokenText }
                if (corrected.isNotBlank()) scope.launch {
                    AudioFocusCoordinator.pausePodcasts()
                    mistakeAudioPlayer.stop()
                    val outputDir = context.cacheDir.resolve("mistake_audio").apply { mkdirs() }
                    val outputFile = File(outputDir, "mistake_${mistake.id}_${System.currentTimeMillis()}.wav")
                    val rendered = runtimeSynthesize(app, corrected, outputFile)
                    if (rendered != null) mistakeAudioPlayer.play(rendered.absolutePath)
                }
            },
            onPracticeInDrills = { mistake ->
                scope.launch {
                    val added = runCatching { mistakeReviewRepository.practiceInDrills(mistake) }.getOrDefault(emptyList())
                    if (added.isNotEmpty()) SentenceBufferScheduler.enqueueOneShot(app)
                }
            },
            onMarkResolved = { id -> scope.launch { mistakeReviewRepository.markResolved(id) } }
        )
    }

    availableUpdate?.let { info ->
        UpdateAvailableDialog(info = info, onDismiss = { availableUpdate = null })
    }
}

private suspend fun runtimeSynthesize(app: SpanishAcceleratorApp, text: String, outputFile: File): File? {
    val result = app.container.localAiRuntime.synthesizeSpeech(
        text,
        voiceId = com.localspanish.accelerator.speech.SpanishVoicePreferences.voiceId(app),
        outputWavFile = outputFile
    )
    return when (result) {
        is AiResult.Success -> result.value
        is AiResult.Failure -> null
    }
}

/**
 * Sleek single-row header: flame streak pill, mastery pill with mini progress ring,
 * unresolved mistakes badge, and a compact status dot.
 */
@Composable
fun SpanishHeader(
    dailyStreak: Int,
    wordsMastered: Int,
    unresolvedMistakes: Int,
    localAiReady: Boolean,
    onOpenMistakes: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val progress = (wordsMastered.toFloat() / 1000f).coerceIn(0f, 1f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(CanvasBackground)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Surface(color = AccentSecondary.copy(alpha = 0.15f), shape = RoundedCornerShape(10.dp)) {
                Text("ES", color = AccentSecondary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp), maxLines = 1)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("${wordsMastered.coerceAtLeast(0)}/1000", color = TextPrimary, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold)
                Box(Modifier.width(48.dp).height(5.dp).background(OutlineSubtle, RoundedCornerShape(999.dp))) {
                    Box(Modifier.fillMaxWidth(progress).height(5.dp).background(if (progress >= 1f) EmeraldAccent else AccentSecondary, RoundedCornerShape(999.dp)))
                }
            }
            StreakPill(count = dailyStreak)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MistakesBadge(count = unresolvedMistakes, onClick = onOpenMistakes)
            Surface(
                color = (if (localAiReady) Color(0xFF10B981) else AccentPrimary).copy(alpha = 0.12f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.heightIn(min = 52.dp).clickable(enabled = !localAiReady) { onOpenSettings() }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Box(Modifier.size(8.dp).background(if (localAiReady) Color(0xFF10B981) else AccentPrimary, RoundedCornerShape(999.dp)))
                    Text(if (localAiReady) "Offline ready" else "Open Settings", color = TextPrimary, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Compact status dot: emerald when offline-ready, amber when setup needed. */
@Composable
private fun StatusDot(ready: Boolean) {
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(
                if (ready) EmeraldAccent else AccentPrimary,
                RoundedCornerShape(999.dp)
            )
    )
}

/** Flame streak pill with tabular figures. */
@Composable
private fun StreakPill(count: Int) {
    Surface(color = SurfaceContainerHigh, shape = RoundedCornerShape(999.dp), border = androidx.compose.foundation.BorderStroke(1.dp, OutlineSubtle)) {
        Text(
            "🔥 ${count.coerceAtLeast(0)}d",
            style = MaterialTheme.typography.bodySmall,
            color = AccentPrimary,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

/** Unresolved mistakes badge. */
@Composable
private fun MistakesBadge(count: Int, onClick: () -> Unit) {
    if (count <= 0) return
    Surface(
        onClick = onClick,
        color = DangerRed.copy(alpha = 0.14f),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, DangerRed.copy(alpha = 0.45f)),
        modifier = Modifier.heightIn(min = 52.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)) {
            Text("!", style = MaterialTheme.typography.labelLarge, color = DangerRed, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
            Text("$count", style = MaterialTheme.typography.labelLarge, color = DangerRed, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Floating pill navigation bar with smooth color + scale transitions.
 * All primary targets are >= 56.dp and sit in the bottom thumb zone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpanishBottomNav(
    selectedTab: SpanishTab,
    onTabSelected: (SpanishTab) -> Unit
) {
    val unselectedColor = TextSecondary

    Surface(
        color = SurfaceContainerLow,
        shape = RoundedCornerShape(24.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        NavigationBar(
            containerColor = Color.Transparent,
            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp),
            tonalElevation = 0.dp
        ) {
            SpanishTab.entries.forEach { tab ->
                val isSelected = selectedTab == tab
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onTabSelected(tab) },
                    alwaysShowLabel = true,
                    modifier = Modifier.heightIn(min = 52.dp),
                    label = {
                        Text(
                            tab.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) AccentPrimary else unselectedColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    icon = {
                        Text(
                            tab.icon,
                            color = if (isSelected) AccentPrimary else unselectedColor
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = AccentPrimary,
                        selectedTextColor = AccentPrimary,
                        unselectedIconColor = unselectedColor,
                        unselectedTextColor = unselectedColor,
                        indicatorColor = AccentPrimaryGlow
                    )
                )
            }
        }
    }
}
