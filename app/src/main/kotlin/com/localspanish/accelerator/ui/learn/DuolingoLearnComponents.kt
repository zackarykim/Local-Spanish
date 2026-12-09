package com.localspanish.accelerator.ui.learn

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import com.localspanish.accelerator.ui.theme.AccentPrimary
import com.localspanish.accelerator.ui.theme.AccentPrimaryLip
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.AccentSecondaryLip
import com.localspanish.accelerator.ui.theme.BottomLip
import com.localspanish.accelerator.ui.theme.CanvasBackground
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.DangerRedLip
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SuccessEmerald
import com.localspanish.accelerator.ui.theme.SuccessEmeraldLip
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.ui.theme.TactileCard
import com.localspanish.accelerator.ui.theme.TextPrimary
import com.localspanish.accelerator.ui.theme.TextSecondary

@Composable
fun LessonUnitPath(
    onStartLesson: () -> Unit,
    modifier: Modifier = Modifier,
    lessonPlan: List<com.localspanish.accelerator.data.repository.LessonPlanItem> = emptyList()
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val headerLesson = lessonPlan.firstOrNull { !it.completed } ?: lessonPlan.firstOrNull()
        val headerCompleted = headerLesson?.completedCount ?: 0
        val headerTarget = headerLesson?.targetVocabularyCount ?: LessonPlanner.ITEMS_PER_SESSION
        val headerProgress = headerLesson?.progressPercent ?: 0

        TactileCard(
            accent = SuccessEmerald,
            shape = RoundedCornerShape(24.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = SuccessEmerald.copy(alpha = 0.15f), shape = RoundedCornerShape(999.dp)) {
                    Text(
                        "UNIT 1 · FOUNDATIONS",
                        color = SuccessEmerald,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                Text(headerLesson?.title ?: "Everyday Spanish", color = TextPrimary, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    headerLesson?.focus ?: "Build listening, speaking, recall, and real replies in one 12-item lesson.",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$headerCompleted / $headerTarget", color = SuccessEmerald, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Box(Modifier.weight(1f).height(9.dp).background(BottomLip, RoundedCornerShape(999.dp))) {
                        Box(Modifier.fillMaxWidth(headerProgress / 100f).height(9.dp).background(SuccessEmerald, RoundedCornerShape(999.dp)))
                    }
                    Text("1 lesson", color = AccentPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        // Curved, Duolingo-style lesson road. First node is ready; later nodes
        // remain visible so learners can see the path without inventing progress.
        val nodeColors = listOf(
            SuccessEmerald to SuccessEmeraldLip,
            AccentSecondary to AccentSecondaryLip,
            AccentPrimary to AccentPrimaryLip,
            SuccessEmerald to SuccessEmeraldLip,
            AccentSecondary to AccentSecondaryLip
        )
        val displayedPlan = if (lessonPlan.isNotEmpty()) lessonPlan.take(5) else (1..5).map { index ->
            com.localspanish.accelerator.data.repository.LessonPlanItem(
                id = "unit-$index",
                title = if (index == 1) "Everyday Spanish" else "Lesson $index",
                focus = "Listening, speaking, recall, replies",
                targetVocabularyCount = LessonPlanner.ITEMS_PER_SESSION,
                completedCount = 0,
                masteredCount = 0,
                completed = false,
                focusWords = emptyList()
            )
        }

        displayedPlan.forEachIndexed { index, lesson ->
            val active = index == displayedPlan.indexOfFirst { !it.completed }.takeIf { it >= 0 } ?: 0
            val accent = nodeColors[index % nodeColors.size]
            val color = when {
                lesson.completed -> SuccessEmerald
                active -> accent.first
                else -> SurfaceContainerHigh
            }
            val lip = when {
                lesson.completed -> SuccessEmeraldLip
                active -> accent.second
                else -> BottomLip
            }
            Surface(
                color = if (active || lesson.completed) accent.first.copy(alpha = 0.08f) else SurfaceContainerLow,
                shape = RoundedCornerShape(18.dp),
                border = androidx.compose.foundation.BorderStroke(if (active) 2.dp else 1.dp, if (active) accent.first else OutlineSubtle),
                modifier = Modifier.fillMaxWidth().clickable(onClick = onStartLesson)
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier.size(58.dp).background(lip, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.size(if (active) 54.dp else 58.dp).offset(y = if (active) (-4).dp else 0.dp).clip(CircleShape).background(color, CircleShape).border(2.dp, TextPrimary.copy(alpha = 0.12f), CircleShape))
                        Text(
                            if (lesson.completed) "✓" else if (active) "★" else (index + 1).toString(),
                            color = if (color == SurfaceContainerHigh) TextSecondary else CanvasBackground,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(lesson.title, color = TextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(if (lesson.completed) "Mastered" else if (lesson.masteredCount > 0) "${lesson.masteredCount} mastered" else "${lesson.completedCount}/${lesson.targetVocabularyCount}", color = if (lesson.completed) SuccessEmerald else AccentPrimary, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        Text(lesson.focus, color = TextSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text("${lesson.targetVocabularyCount} vocabulary · ${lesson.completedCount} started · ${lesson.masteredCount} mastered", color = MutedText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Box(Modifier.fillMaxWidth().height(6.dp).background(BottomLip, RoundedCornerShape(999.dp))) {
                            Box(Modifier.fillMaxWidth(lesson.progressPercent / 100f).height(6.dp).background(if (lesson.completed) SuccessEmerald else accent.first, RoundedCornerShape(999.dp)))
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        TactileButton(
            onClick = onStartLesson,
            accent = SuccessEmerald,
            accentLip = SuccessEmeraldLip,
            contentColor = CanvasBackground,
            minHeight = 58.dp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        ) {
            Text("Start Lesson", fontWeight = FontWeight.Bold, color = CanvasBackground)
        }
    }
}

@Composable
fun LessonCelebration(
    onStartAnother: () -> Unit,
    onOpenMistakes: () -> Unit = {},
    onReturnToPath: () -> Unit = onStartAnother,
    summary: com.localspanish.accelerator.ui.learn.SessionSummary? = null
) {
    var shown by remember { mutableStateOf(false) }
    val burst by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(650),
        label = "celebration"
    )
    LaunchedEffect(Unit) { shown = true }

    Column(
        Modifier.fillMaxSize().padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Lightweight local confetti: no animation dependency or network asset.
        Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
            val dots = listOf(
                SuccessEmerald, AccentPrimary, AccentSecondary, DangerRed, AccentPrimary, SuccessEmerald
            )
            dots.forEachIndexed { i, color ->
                val angle = (i * 60.0) * Math.PI / 180.0
                val radius = 48.dp * burst
                Box(
                    Modifier
                        .offset(
                            x = kotlin.math.cos(angle).dp * radius.value,
                            y = kotlin.math.sin(angle).dp * radius.value
                        )
                        .size(8.dp)
                        .background(color, CircleShape)
                )
            }
            Surface(color = SuccessEmerald.copy(alpha = 0.15f), shape = CircleShape, modifier = Modifier.size(84.dp)) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text("🎉", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Lesson complete!", color = TextPrimary, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(
            "${summary?.itemsCompleted ?: 12} / 12 exercises · keep your streak alive",
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )

        Surface(color = SurfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SummaryLine("Words leveled up", "${summary?.wordsLeveledUp?.size ?: 0}")
                SummaryLine("Words mastered", "${summary?.wordsMastered ?: 0}")
                SummaryLine("Mistakes logged", "${summary?.mistakesLogged ?: 0}")
                SummaryLine("Time", "${summary?.elapsedSeconds ?: 0}s")
            }
        }

        TactileButton(
            onClick = onStartAnother,
            accent = SuccessEmerald,
            accentLip = SuccessEmeraldLip,
            contentColor = CanvasBackground,
            minHeight = 58.dp,
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp)
        ) { Text("Next lesson", color = CanvasBackground, fontWeight = FontWeight.Bold) }
        TactileButton(
            onClick = onOpenMistakes,
            accent = AccentSecondary,
            accentLip = AccentSecondaryLip,
            contentColor = CanvasBackground,
            minHeight = 52.dp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        ) { Text("Review mistakes", color = CanvasBackground) }
        TactileButton(
            onClick = onReturnToPath,
            accent = SurfaceContainerHigh,
            accentLip = BottomLip,
            contentColor = TextPrimary,
            minHeight = 52.dp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        ) { Text("Return to unit path", color = TextPrimary) }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = TextPrimary, fontWeight = FontWeight.SemiBold)
    }
}
