package com.localspanish.accelerator.ui.setup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.domain.ai.AiComponentSelfTest
import com.localspanish.accelerator.domain.ai.ComponentSelfTestResult
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.ui.theme.AmberAccent
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.ElevatedCard
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OffWhiteText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import kotlinx.coroutines.launch

@Composable
fun AiSelfTestPanel() {
    val context = LocalContext.current
    val app = remember { context.applicationContext as? SpanishAcceleratorApp }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ComponentSelfTestResult>>(emptyList()) }

    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Run AI Component Self-Test", color = OffWhiteText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Tests one-by-one: 1) LLM  2) Spanish TTS  3) ASR + VAD, with exact timing + error details.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = {
                    if (app != null && !running) scope.launch {
                        running = true
                        results = emptyList()
                        try {
                            results = AiComponentSelfTest.run(
                                app.container.localAiRuntime,
                                context.cacheDir.resolve("selftest").apply { mkdirs() }
                            )
                        } catch (t: Throwable) {
                            results = listOf(ComponentSelfTestResult("Self-Test harness", false, 0, t.message ?: t.toString()))
                            CrashLog.init(context).record(t, "self-test")
                        } finally {
                            running = false
                        }
                    }
                },
                enabled = !running,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = Color(0xFF111111))
            ) { Text(if (running) "Running self-tests…" else "Run AI Component Self-Test") }

            for (result in results) {
                val ok = result.passed
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (ok) "✓" else "✗", color = if (ok) EmeraldAccent else DangerRed, fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f)) {
                        Text(result.name, color = OffWhiteText, style = MaterialTheme.typography.bodyMedium)
                        Text("${result.durationMs} ms", color = MutedText, style = MaterialTheme.typography.bodySmall)
                        result.error?.let { Text(it, color = if (ok) MutedText else DangerRed, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

@Composable
fun CrashLogViewer() {
    var crashText by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }
    val context = LocalContext.current

    LaunchedEffect(refreshTick) {
        crashText = CrashLog.init(context).readLastCrash()
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedCard),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Diagnostics & Crash Log", color = OffWhiteText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("external files dir / logs / last_crash.txt — no ADB needed.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            val text = crashText
            if (text.isNullOrBlank()) {
                Text("No crash log recorded yet.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    item {
                        Text(text.take(8000), color = MutedText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { refreshTick += 1 }, modifier = Modifier.weight(1f).heightIn(min = 52.dp), border = BorderStroke(1.dp, OutlineSubtle)) { Text("Refresh") }
                Button(
                    onClick = { CrashLog.init(context).clear(); refreshTick += 1 },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed, contentColor = Color.White)
                ) { Text("Clear") }
            }
        }
    }
}
