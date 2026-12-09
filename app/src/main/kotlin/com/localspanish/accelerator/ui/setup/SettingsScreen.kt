package com.localspanish.accelerator.ui.setup

import androidx.compose.runtime.Composable
import com.localspanish.accelerator.SpanishAcceleratorApp

/** Dedicated settings destination. Models, permissions, downloads, and diagnostics are never required at app launch. */
@Composable
fun SettingsScreen(onContinue: () -> Unit = {}) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as SpanishAcceleratorApp
    FirstRunModelSetupScreen(
        onContinue = onContinue,
        downloadManager = app.container.modelDownloadManager
    )
}
