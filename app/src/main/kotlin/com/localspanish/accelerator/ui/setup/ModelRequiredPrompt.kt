package com.localspanish.accelerator.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.localspanish.accelerator.ui.theme.CanvasBackground
import com.localspanish.accelerator.ui.theme.EmeraldAccent
import com.localspanish.accelerator.ui.theme.MutedText
import com.localspanish.accelerator.ui.theme.OffWhiteText

@Composable
fun ModelRequiredPrompt(
    title: String,
    missingModels: List<String>,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(color = CanvasBackground, modifier = modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(title, color = OffWhiteText, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                if (missingModels.isEmpty()) "A required offline model isn’t ready yet." else "Missing or incomplete: ${missingModels.joinToString(", ")}.",
                color = MutedText,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp, bottom = 18.dp)
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF111111))
            ) { Text("Open Settings", fontWeight = FontWeight.Bold) }
            Text("You can learn without native rendered audio; podcasts and conversation need their local models.", color = MutedText, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
        }
    }
}
