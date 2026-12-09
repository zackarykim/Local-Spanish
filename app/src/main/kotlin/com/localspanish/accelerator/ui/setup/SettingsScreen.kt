package com.localspanish.accelerator.ui.setup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.SpanishAcceleratorApp
import com.localspanish.accelerator.updates.UpdateCard

/** Dedicated settings destination. Models, permissions, downloads, and diagnostics are never required at app launch. */
@Composable
fun SettingsScreen(onContinue: () -> Unit = {}) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as SpanishAcceleratorApp
    Column(Modifier.fillMaxSize()) {
        UpdateCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        Box(Modifier.weight(1f)) {
            FirstRunModelSetupScreen(
                onContinue = onContinue,
                downloadManager = app.container.modelDownloadManager
            )
        }
    }
}
