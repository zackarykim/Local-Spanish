package com.localspanish.accelerator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.data.db.MistakeLogEntity
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OledCanvas
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.SubtleBorder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MistakeReviewSheet(
    mistakes: List<MistakeLogEntity>,
    onDismiss: () -> Unit,
    onPlayNativeAudio: (MistakeLogEntity) -> Unit,
    onPracticeInDrills: (MistakeLogEntity) -> Unit,
    onMarkResolved: (Long) -> Unit,
    sheetState: androidx.compose.material3.SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
) {
    var showResolved by remember { mutableStateOf(false) }
    val visibleMistakes = remember(mistakes, showResolved) {
        mistakes.filter { showResolved || !it.resolved }.sortedByDescending { it.createdAt }
    }
    val unresolvedCount = mistakes.count { !it.resolved }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = ElevatedCard, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Mistake Review", color = OffWhiteText, style = MaterialTheme.typography.headlineSmall)
                Surface(color = if (unresolvedCount > 0) AmberAccent else EmeraldAccent, shape = RoundedCornerShape(999.dp)) {
                    Text(
                        "$unresolvedCount unresolved",
                        color = if (unresolvedCount > 0) Color(0xFF111111) else Color(0xFF07130E),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            }
            Text("User speech → native recast + short explanation. Play, practice, resolve.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { showResolved = !showResolved }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(if (showResolved) "Show unresolved only" else "Show resolved too")
            }
            HorizontalDivider(color = SubtleBorder)

            if (visibleMistakes.isEmpty()) {
                Text(if (mistakes.isEmpty()) "No mistakes logged yet." else "No unresolved mistakes.", color = MutedText, style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(visibleMistakes, key = { it.id }) { mistake ->
                        MistakeReviewCard(
                            mistake = mistake,
                            onPlayNativeAudio = { onPlayNativeAudio(mistake) },
                            onPracticeInDrills = { onPracticeInDrills(mistake) },
                            onMarkResolved = { onMarkResolved(mistake.id) }
                        )
                    }
                }
            }

            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))) {
                Text("Close")
            }
        }
    }
}

@Composable
private fun MistakeReviewCard(
    mistake: MistakeLogEntity,
    onPlayNativeAudio: () -> Unit,
    onPracticeInDrills: () -> Unit,
    onMarkResolved: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = OledCanvas), shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, SubtleBorder)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(mistake.sourceScreen, color = MutedText, style = MaterialTheme.typography.bodySmall)
                Text(if (mistake.resolved) "Resolved" else "Open", color = if (mistake.resolved) EmeraldAccent else AmberAccent, style = MaterialTheme.typography.labelLarge)
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("You said", color = MutedText, style = MaterialTheme.typography.bodySmall)
                Text(mistake.userSpokenText.ifBlank { "(blank)" }, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider(color = SubtleBorder)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Corrected Spanish / native recast", color = EmeraldAccent, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                Text(mistake.correctedSpanishText.ifBlank { mistake.userSpokenText }, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
            }
            Text(mistake.explanationShort, color = MutedText, style = MaterialTheme.typography.bodySmall)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onPlayNativeAudio, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Play Native Audio", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Button(onClick = onPracticeInDrills, modifier = Modifier.weight(1f).heightIn(min = 52.dp), colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF07130E))) { Text("Practice in Drills", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (!mistake.resolved) {
                OutlinedButton(onClick = onMarkResolved, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Mark Resolved") }
            }
        }
    }
}
