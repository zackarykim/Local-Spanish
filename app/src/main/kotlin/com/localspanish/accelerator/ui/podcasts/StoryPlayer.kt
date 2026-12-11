package com.localspanish.accelerator.ui.podcasts

import android.content.Context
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localspanish.accelerator.domain.lesson.SpanishTokenization
import com.localspanish.accelerator.podcasts.WordLookup
import com.localspanish.accelerator.ui.theme.AccentPrimary
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.BottomLip
import com.localspanish.accelerator.ui.theme.CanvasBackground
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SuccessEmerald
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TactileButton
import com.localspanish.accelerator.ui.theme.TextPrimary
import com.localspanish.accelerator.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/** One revealed turn of a story episode. */
data class StoryTurn(
    val role: String, // "narrator" | "speaker_a" | "speaker_b"
    val spanish: String,
    val english: String
) {
    val isNarrator: Boolean get() = role == "narrator"
    val displayName: String
        get() = when (role) {
            "narrator" -> "Narrador"
            "speaker_b" -> "Luis"
            else -> "Ana"
        }
}

/** Maps legacy speaker labels to the story roles. */
fun normalizeStoryRole(raw: String, index: Int = 0): String = when (raw.trim().lowercase()) {
    "narrator", "narrador", "narrative" -> "narrator"
    "speaker_a", "speaker a", "host_a", "a", "female", "f", "woman", "speaker_female", "speaker1", "host_female" -> "speaker_a"
    "speaker_b", "speaker b", "host_b", "b", "male", "m", "man", "speaker_male", "speaker2", "host_male" -> "speaker_b"
    else -> if (index % 2 == 0) "speaker_a" else "speaker_b"
}

/** Decodes the stored episode JSON into story turns (legacy episodes included). */
fun decodeStoryTurns(segmentsJson: String): List<StoryTurn> =
    com.localspanish.accelerator.podcasts.decodePodcastSegments(segmentsJson)
        .mapIndexed { index, segment ->
            StoryTurn(
                role = normalizeStoryRole(segment.speaker, index),
                spanish = segment.spanishText,
                english = segment.englishText
            )
        }

/** Per-episode completion + XP stored locally (no schema migration needed). */
class StoryProgressStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("story_progress", Context.MODE_PRIVATE)

    fun isCompleted(episodeId: Long): Boolean = prefs.getBoolean("completed_$episodeId", false)
    fun totalXp(): Int = prefs.getInt("xp", 0)

    fun markCompleted(episodeId: Long, xp: Int = 10) {
        if (isCompleted(episodeId)) return
        prefs.edit()
            .putBoolean("completed_$episodeId", true)
            .putInt("xp", totalXp() + xp)
            .apply()
    }
}

/**
 * Duolingo-Stories-style interactive player: turns reveal one by one, every
 * line can be replayed, words are tappable, and a comprehension check finishes
 * the episode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoryPlayerScreen(
    title: String,
    turns: List<StoryTurn>,
    alreadyCompleted: Boolean,
    onClose: () -> Unit,
    onSpeak: (text: String, role: String, onDone: () -> Unit) -> Unit,
    lookupWord: suspend (String) -> WordLookup?,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (turns.isEmpty()) {
        Column(
            modifier = modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("This episode has no dialogue.", color = TextSecondary)
            TextButton(onClick = onClose) { Text("Close", color = AccentSecondary) }
        }
        return
    }

    var revealed by remember(turns) { mutableStateOf(1) }
    var hideEnglish by remember { mutableStateOf(false) }
    var autoPlay by remember { mutableStateOf(false) }
    var activeWord by remember { mutableStateOf<String?>(null) }
    var activeLookup by remember { mutableStateOf<WordLookup?>(null) }
    var lookupBusy by remember { mutableStateOf(false) }
    var checkAnswered by remember { mutableStateOf(alreadyCompleted) }
    var checkCorrect by remember { mutableStateOf(alreadyCompleted) }
    var checkSelected by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val progress = revealed.toFloat() / turns.size.toFloat()

    fun speakTurn(turn: StoryTurn, onDone: () -> Unit = {}) {
        onSpeak(turn.spanish, turn.role, onDone)
    }

    fun advance() {
        if (revealed >= turns.size) return
        revealed += 1
        val turn = turns[revealed - 1]
        speakTurn(turn) {
            if (autoPlay && revealed < turns.size) advance()
        }
    }

    LaunchedEffect(revealed) {
        listState.animateScrollToItem(revealed.coerceAtLeast(0))
    }

    // Comprehension check: who said this line?
    val checkTurn = remember(turns) {
        turns.filter { !it.isNarrator }.maxByOrNull { it.spanish.length } ?: turns.first()
    }
    val checkOptions = remember(turns, checkTurn) {
        val roles = turns.map { it.role }.filter { it != "narrator" }.distinct()
        val names = when {
            roles.size >= 2 -> listOf("Ana (voz A)" to "speaker_a", "Luis (voz B)" to "speaker_b")
            checkTurn.role == "speaker_b" -> listOf("Luis (voz B)" to "speaker_b", "Ana (voz A)" to "speaker_a")
            else -> listOf("Ana (voz A)" to "speaker_a", "Luis (voz B)" to "speaker_b")
        }
        names
    }

    Column(modifier.fillMaxSize()) {
        // ── Top bar: close + progress + toggles ──
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = onClose,
                shape = CircleShape,
                color = SurfaceContainerHigh,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("✕", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
            }
            Box(Modifier.weight(1f).height(10.dp).background(BottomLip, RoundedCornerShape(999.dp))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(10.dp).background(SuccessEmerald, RoundedCornerShape(999.dp)))
            }
            TogglePill(label = if (autoPlay) "AUTO" else "TAP", active = autoPlay, onClick = {
                autoPlay = !autoPlay
                if (autoPlay) {
                    speakTurn(turns[revealed - 1]) {
                        if (autoPlay && revealed < turns.size) advance()
                    }
                }
            })
            TogglePill(label = if (hideEnglish) "ES" else "EN", active = !hideEnglish, onClick = { hideEnglish = !hideEnglish })
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        ) {
            item(key = "hero") {
                HeroHeader(
                    title = title,
                    onSpeakTitle = { onSpeak(title, "narrator") {} }
                )
            }
            itemsIndexed(turns.take(revealed), key = { index, _ -> "turn_$index" }) { index, turn ->
                if (turn.isNarrator) {
                    NarratorBlock(
                        turn = turn,
                        showEnglish = !hideEnglish,
                        onSpeak = { speakTurn(turn) },
                        onWordTap = { word ->
                            activeWord = word
                            activeLookup = null
                            lookupBusy = true
                            scope.launch {
                                activeLookup = try { lookupWord(word) } catch (_: Throwable) { null }
                                lookupBusy = false
                                onSpeak(word, turn.role) {}
                            }
                        }
                    )
                } else {
                    CharacterBubble(
                        turn = turn,
                        index = index,
                        showEnglish = !hideEnglish,
                        onSpeak = { speakTurn(turn) },
                        onWordTap = { word ->
                            activeWord = word
                            activeLookup = null
                            lookupBusy = true
                            scope.launch {
                                activeLookup = try { lookupWord(word) } catch (_: Throwable) { null }
                                lookupBusy = false
                                onSpeak(word, turn.role) {}
                            }
                        }
                    )
                }
            }
            if (revealed >= turns.size) {
                item(key = "check") {
                    ComprehensionCheck(
                        prompt = checkTurn.spanish,
                        options = checkOptions,
                        answered = checkAnswered,
                        correct = checkCorrect,
                        selectedRole = checkSelected,
                        onAnswer = { role ->
                            checkSelected = role
                            checkAnswered = true
                            checkCorrect = role == checkTurn.role
                            if (checkCorrect) onComplete()
                        }
                    )
                }
            }
        }

        // ── Word tooltip ──
        activeWord?.let { word ->
            Surface(
                color = SurfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, OutlineSubtle),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(word, color = TextPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        when {
                            lookupBusy -> Text("Looking up…", color = MutedText, style = MaterialTheme.typography.bodySmall)
                            activeLookup != null -> Text(activeLookup?.english.orEmpty(), color = AccentSecondary, style = MaterialTheme.typography.bodySmall)
                            else -> Text("No translation found.", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton(onClick = { activeWord = null }) { Text("✕", color = MutedText) }
                }
            }
        }

        // ── Bottom action bar ──
        Surface(color = CanvasBackground, shadowElevation = 8.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (revealed >= turns.size && !checkCorrect) {
                    Text("Answer the quick check above to finish the story.", color = MutedText, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                TactileButton(
                    onClick = { advance() },
                    enabled = revealed < turns.size,
                    accent = SuccessEmerald,
                    accentLip = Color(0xFF46A302),
                    contentColor = CanvasBackground,
                    minHeight = 56.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (revealed < turns.size) "CONTINUE" else "STORY COMPLETE", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun TogglePill(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (active) AccentSecondary.copy(alpha = 0.18f) else SurfaceContainerHigh,
        border = BorderStroke(1.dp, if (active) AccentSecondary else OutlineSubtle),
        modifier = Modifier.heightIn(min = 44.dp)
    ) {
        Text(
            label,
            color = if (active) AccentSecondary else TextSecondary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun HeroHeader(title: String, onSpeakTitle: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HostsIllustration()
        Surface(
            onClick = onSpeakTitle,
            shape = CircleShape,
            color = AccentSecondary.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, AccentSecondary.copy(alpha = 0.5f)),
            modifier = Modifier.size(52.dp)
        ) {
            Box(contentAlignment = Alignment.Center) { Text("🔊", fontSize = 22.sp) }
        }
        Text(
            title,
            color = TextPrimary,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
    }
}

/** Rounded-square vector-ish illustration card with two distinct hosts. */
@Composable
private fun HostsIllustration() {
    Box(
        modifier = Modifier
            .size(118.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF1CB0F6), Color(0xFF58CC02), Color(0xFFFF9600))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            HostAvatar(face = "👩🏽", background = Color(0xFF58CC02))
            HostAvatar(face = "👨🏽", background = Color(0xFFFF9600))
        }
        Text("🎙", fontSize = 20.sp, modifier = Modifier.padding(top = 66.dp))
    }
}

@Composable
private fun HostAvatar(face: String, background: Color) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(background)
            .border(3.dp, Color.White.copy(alpha = 0.85f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(face, fontSize = 24.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NarratorBlock(
    turn: StoryTurn,
    showEnglish: Boolean,
    onSpeak: () -> Unit,
    onWordTap: (String) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Surface(onClick = onSpeak, shape = CircleShape, color = AccentSecondary.copy(alpha = 0.16f), modifier = Modifier.size(30.dp)) {
                Box(contentAlignment = Alignment.Center) { Text("🔊", fontSize = 13.sp, color = AccentSecondary) }
            }
            Text("NARRADOR", color = AccentSecondary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
        TappableWords(turn.spanish, color = TextSecondary, onWordTap = onWordTap)
        if (showEnglish && turn.english.isNotBlank()) {
            Text(turn.english, color = MutedText, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CharacterBubble(
    turn: StoryTurn,
    index: Int,
    showEnglish: Boolean,
    onSpeak: () -> Unit,
    onWordTap: (String) -> Unit
) {
    val isA = turn.role != "speaker_b"
    val accent = if (isA) SuccessEmerald else AccentPrimary
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.2f))
                .border(1.dp, accent.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(if (isA) "👩🏽" else "👨🏽", fontSize = 18.sp)
        }
        Surface(
            color = Color(0xFF182026),
            shape = RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 16.dp),
            border = BorderStroke(1.dp, OutlineSubtle),
            modifier = Modifier.weight(1f)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(turn.displayName, color = accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Surface(onClick = onSpeak, shape = CircleShape, color = accent.copy(alpha = 0.16f), modifier = Modifier.size(28.dp)) {
                        Box(contentAlignment = Alignment.Center) { Text("🔊", fontSize = 12.sp) }
                    }
                }
                TappableWords(turn.spanish, color = TextPrimary, onWordTap = onWordTap)
                if (showEnglish && turn.english.isNotBlank()) {
                    Text(turn.english, color = MutedText, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TappableWords(text: String, color: Color, onWordTap: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val tokens = remember(text) { SpanishTokenization.wordTokens(text) }
        tokens.forEach { token ->
            Text(
                text = token.text,
                color = color,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .dottedUnderline(AccentSecondary.copy(alpha = 0.55f))
                    .clickable { onWordTap(token.text) }
                    .padding(horizontal = 1.dp, vertical = 2.dp)
            )
        }
    }
}

/** Draws a subtle dotted underline (Compose has no dotted TextDecoration). */
private fun Modifier.dottedUnderline(color: Color): Modifier = drawBehind {
    val dotRadius = 1.dp.toPx() / 2f
    val spacing = 4.dp.toPx()
    val y = size.height - 1.dp.toPx()
    var x = 0f
    while (x < size.width) {
        drawCircle(color = color, radius = dotRadius, center = Offset(x + dotRadius, y))
        x += spacing
    }
}

@Composable
private fun ComprehensionCheck(
    prompt: String,
    options: List<Pair<String, String>>,
    answered: Boolean,
    correct: Boolean,
    selectedRole: String?,
    onAnswer: (String) -> Unit
) {
    Surface(
        color = SurfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Quick check", color = AccentSecondary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text("¿Quién dijo: «$prompt»?", color = TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            options.forEach { (label, role) ->
                val isSelected = selectedRole == role
                OutlinedButton(
                    onClick = { if (!correct) onAnswer(role) },
                    enabled = !correct,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                    border = BorderStroke(
                        1.dp,
                        when {
                            isSelected && correct -> SuccessEmerald
                            isSelected && answered && !correct -> DangerRed
                            else -> OutlineSubtle
                        }
                    )
                ) { Text(label, maxLines = 1) }
            }
            if (answered) {
                if (correct) {
                    Text("¡Correcto! +10 XP", color = SuccessEmerald, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                } else {
                    Text("Not quite - try again.", color = DangerRed, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
