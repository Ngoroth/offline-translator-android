package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private val lightColors = lightColorScheme()
private val darkColors = darkColorScheme(
    primary = Color(0xFFCCB5FF),
    onPrimary = Color(0xFF372059),
    primaryContainer = Color(0xFF392E51),
    onPrimaryContainer = Color(0xFFF2E9FF),
    secondaryContainer = Color(0xFF4C4064),
    onSecondaryContainer = Color(0xFFF8EDFF),
    background = Color(0xFF16141C),
    onBackground = Color(0xFFF4F0FC),
    surface = Color(0xFF16141C),
    onSurface = Color(0xFFF4F0FC),
    onSurfaceVariant = Color(0xFFD2CADF),
    surfaceContainerLowest = Color(0xFF100E15),
    surfaceContainerLow = Color(0xFF211E2B),
    surfaceContainer = Color(0xFF27232F),
    surfaceContainerHigh = Color(0xFF302B3B),
    surfaceContainerHighest = Color(0xFF393346),
    outline = Color(0xFFA79CB8),
    outlineVariant = Color(0xFF605672),
)

@Composable
internal fun TranslatorTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) darkColors else lightColors) {
        // MaterialTheme alone does not paint the window or supply a default content color.
        Surface(Modifier.fillMaxSize(), content = content)
    }
}

@Composable
internal fun mainActionColors() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
    ButtonDefaults.buttonColors(disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
} else ButtonDefaults.buttonColors()
