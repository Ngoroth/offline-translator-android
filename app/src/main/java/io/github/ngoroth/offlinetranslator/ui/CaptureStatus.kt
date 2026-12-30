package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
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
    val backdrop: Color,
    val panel: Color,
    val ink: Color,
)

/** Derive every visual cue from the same localized status, never from the processing phase alone. */
@Composable
internal fun captureIndicator(status: Int): CaptureIndicator {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return when (status) {
        R.string.conversation_capture_active, R.string.listening_microphone -> if (dark) {
            CaptureIndicator(status, true, Color(0xFF131D1B), Color(0xFF193A30), Color(0xFF95EBC1))
        } else {
            CaptureIndicator(status, true, Color(0xFFF1F6EE), Color(0xFFDCE9D6), Color(0xFF195732))
        }
        R.string.conversation_capture_wait -> if (dark) {
            CaptureIndicator(status, false, Color(0xFF211C16), Color(0xFF40311F), Color(0xFFFFD38B))
        } else {
            CaptureIndicator(status, false, Color(0xFFFAF5EA), Color(0xFFF1E3C6), Color(0xFF704600))
        }
        else -> CaptureIndicator(status, false, colors.surface, colors.surfaceColorAtElevation(3.dp), colors.onSurfaceVariant)
    }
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
            color = indicator.ink,
            textAlign = TextAlign.Center,
        )
    }
}
