package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.R

internal data class CaptureIndicator(
    val label: Int,
    val active: Boolean,
    val ink: Color,
)

/** Derive every visual cue from the same localized status, never from the processing phase alone. */
@Composable
internal fun captureIndicator(status: Int): CaptureIndicator {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val active = status == R.string.conversation_capture_active || status == R.string.listening_microphone
    val ink = when {
        active -> if (dark) Color(0xFF95EBC1) else Color(0xFF195732)
        status == R.string.conversation_capture_wait -> if (dark) Color(0xFFFFD38B) else Color(0xFF704600)
        else -> colors.onSurfaceVariant
    }
    return CaptureIndicator(status, active, ink)
}

@Composable
internal fun CaptureStatus(
    indicator: CaptureIndicator,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.titleLarge,
) {
    val idle = indicator.label == R.string.conversation_capture_off
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            painterResource(if (indicator.active) R.drawable.conversation_microphone else R.drawable.conversation_microphone_off),
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = indicator.ink,
        )
        Text(
            stringResource(indicator.label),
            modifier = Modifier.weight(1f, fill = false),
            style = textStyle,
            fontWeight = if (idle) FontWeight.Normal else FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
