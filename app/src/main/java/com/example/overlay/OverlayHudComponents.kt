package com.example.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MonoTypography

// [BLOCK: THEME_AND_DESIGN_SYSTEM]
/**
 * Shared floating Micro-Nudge D-Pad (↑ ↓ ← → by 1px / 5px) with live monospace (X, Y) readout
 * used by both TriggerOverlayController and CanvasOverlayController popovers.
 */
@Composable
fun MicroNudgeDPad(
    xCoord: Int,
    yCoord: Int,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onNudge: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var stepPx by remember { mutableIntStateOf(1) }
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh.copy(alpha = 0.92f))
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "XY ($xCoord, $yCoord)px",
                style = MonoTypography.readoutMedium,
                color = accentColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1, 5).forEach { step ->
                    val selected = stepPx == step
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) accentColor.copy(alpha = 0.18f) else colors.surfaceContainer)
                            .border(
                                1.dp,
                                if (selected) accentColor else colors.outlineVariant,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { stepPx = step }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${step}px",
                            style = MonoTypography.readoutSmall,
                            color = if (selected) accentColor else colors.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DPadButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = "Nudge left ${stepPx}px",
                accentColor = accentColor,
                onClick = { onNudge(-stepPx, 0) }
            )
            DPadButton(
                icon = Icons.Default.KeyboardArrowUp,
                contentDescription = "Nudge up ${stepPx}px",
                accentColor = accentColor,
                onClick = { onNudge(0, -stepPx) }
            )
            DPadButton(
                icon = Icons.Default.KeyboardArrowDown,
                contentDescription = "Nudge down ${stepPx}px",
                accentColor = accentColor,
                onClick = { onNudge(0, stepPx) }
            )
            DPadButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Nudge right ${stepPx}px",
                accentColor = accentColor,
                onClick = { onNudge(stepPx, 0) }
            )
        }
    }
}

@Composable
private fun DPadButton(
    icon: ImageVector,
    contentDescription: String,
    accentColor: Color,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainer)
            .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = accentColor,
            modifier = Modifier.size(20.dp)
        )
    }
}
