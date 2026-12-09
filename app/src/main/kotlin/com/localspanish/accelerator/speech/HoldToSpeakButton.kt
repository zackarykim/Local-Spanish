package com.localspanish.accelerator.speech

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.localspanish.accelerator.ui.theme.AmberAccent

@Composable
fun HoldToSpeakButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = "Hold to Speak",
    recordingLabel: String = "Listening… release to check",
    onSamples: (FloatArray) -> Unit,
    onError: (String) -> Unit = {},
    onPermissionRequired: () -> Unit = {},
    onRecordingStart: () -> Unit = {}
) {
    val recorder = remember { MicSampleRecorder() }
    var recording by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) {
                recorder.cancel()
                recording = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            recorder.cancel()
        }
    }

    val pressModifier = Modifier.pointerInput(enabled) {
        if (!enabled) {
            detectTapGestures(onTap = { onPermissionRequired() })
            return@pointerInput
        }

        detectTapGestures(
            onPress = {
                onRecordingStart()
                val started = recorder.start()
                if (!started) {
                    onError(recorder.lastError ?: "Could not start microphone")
                } else {
                    recording = true
                    tryAwaitRelease()
                    recording = false
                    val samples = recorder.stop()
                    if (samples.isEmpty()) {
                        onError(recorder.lastError?.let { "Microphone error: $it" } ?: "No speech was recorded. Try again.")
                    } else {
                        onSamples(samples)
                    }
                }
            }
        )
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .then(pressModifier),
        shape = RoundedCornerShape(18.dp),
        color = if (recording) AmberAccent else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (recording) Color(0xFF111111) else MaterialTheme.colorScheme.onSurface,
        tonalElevation = if (recording) 4.dp else 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (recording) recordingLabel else label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
