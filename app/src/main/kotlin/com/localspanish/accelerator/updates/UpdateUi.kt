package com.localspanish.accelerator.updates

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.ui.theme.AccentSecondary
import com.localspanish.accelerator.ui.theme.DangerRed
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OutlineSubtle
import com.localspanish.accelerator.ui.theme.SuccessEmerald
import com.localspanish.accelerator.ui.theme.SurfaceContainerHigh
import com.localspanish.accelerator.ui.theme.SurfaceContainerLow
import com.localspanish.accelerator.ui.theme.TextPrimary
import com.localspanish.accelerator.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/** Prompt shown when GitHub has a newer release than the installed app. */
@Composable
fun UpdateAvailableDialog(info: UpdateInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceContainerHigh,
        title = {
            Text("Update available", color = TextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    "v${info.currentVersion} → v${info.latestVersion}",
                    color = AccentSecondary,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                if (info.notes.isNotBlank()) {
                    Text(
                        info.notes,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    "Download the new APK from the release page, then install it over this app.",
                    color = MutedText,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    UpdateChecker.openReleasePage(context, info.releaseUrl)
                    onDismiss()
                }
            ) { Text("Update", color = SuccessEmerald, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Later", color = TextSecondary) }
        }
    )
}

/** Compact "check for updates" card for the Settings screen. */
@Composable
fun UpdateCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVersion = remember { UpdateChecker.currentVersionName(context) }
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var available by remember { mutableStateOf<UpdateInfo?>(null) }

    Surface(
        color = SurfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, OutlineSubtle),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("App updates", color = TextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Local Spanish v$currentVersion · checked against GitHub releases", color = MutedText, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                enabled = !checking,
                onClick = {
                    scope.launch {
                        checking = true
                        status = "Checking GitHub…"
                        when (val result = UpdateChecker.checkForUpdate(currentVersion)) {
                            is UpdateCheckResult.UpdateAvailable -> {
                                available = result.info
                                status = null
                            }
                            UpdateCheckResult.UpToDate -> status = "You're on the latest version."
                            is UpdateCheckResult.Failed -> status = "Couldn't check for updates: ${result.message}"
                        }
                        checking = false
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(if (checking) "Checking…" else "Check for updates") }
            status?.let {
                Text(
                    it,
                    color = if (it.startsWith("Couldn't")) DangerRed else TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    available?.let { info ->
        UpdateAvailableDialog(info = info, onDismiss = { available = null })
    }
}
