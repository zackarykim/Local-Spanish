package com.localspanish.accelerator.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun TactileButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    accent: Color = AccentPrimary,
    accentLip: Color = AccentPrimaryLip,
    contentColor: Color = Color(0xFF111111),
    shape: RoundedCornerShape = RoundedCornerShape(16.dp),
    minHeight: Dp = ThumbZoneMinHeight,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressOffset by animateFloatAsState(
        targetValue = if (isPressed && enabled) 3f else 0f,
        animationSpec = spring(stiffness = 400f, dampingRatio = 20f),
        label = "press"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(minHeight + BottomLipThickness)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    if (enabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onClick()
                    }
                }
            )
            .shadow(4.dp, shape = shape),
        contentAlignment = Alignment.TopCenter
    ) {
        // Duolingo-style bottom lip: a darker underlay revealed at rest and
        // covered as the tactile face presses downward.
        Box(Modifier.matchParentSize().background(if (enabled) accentLip else accentLip.copy(alpha = 0.45f), shape))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(minHeight)
                .offset(y = pressOffset.dp)
                .clip(shape)
                .background(if (enabled) accent else accent.copy(alpha = 0.42f), shape)
                .border(if (enabled) 1.dp else 0.dp, if (enabled) accentLip.copy(alpha = 0.30f) else accentLip.copy(alpha = 0.15f), shape)
                .padding(contentPadding),
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides if (enabled) contentColor else contentColor.copy(alpha = 0.55f)) {
                content()
            }
        }
    }
}

@Composable
fun TactileCard(
    modifier: Modifier = Modifier,
    accent: Color = AccentPrimary,
    shape: RoundedCornerShape = RoundedCornerShape(20.dp),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .background(SurfaceContainerLow, shape)
            .border(2.dp, OutlineStrong, shape)
            .border(BottomLipThickness, BottomLip, shape)
            .shadow(6.dp, shape = shape)
            .padding(contentPadding)
    ) { content() }
}

@Composable
fun HUDPill(
    label: String,
    subtitle: String? = null,
    accent: Color = AccentPrimary,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(SurfaceContainerHigh, RoundedCornerShape(14.dp))
            .border(1.dp, OutlineSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).background(accent, RoundedCornerShape(999.dp)))
            Box(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = TextPrimary, fontWeight = FontWeight.SemiBold)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
fun TactileButtonText(label: String, color: Color = Color(0xFF111111)) {
    Text(label, color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
}
