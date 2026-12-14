package io.github.ngoroth.offlinetranslator

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class HomeMode(val label: Int) {
    Conversation(R.string.mode_conversation), Listening(R.string.mode_listening), Text(R.string.mode_text),
}

@Composable
internal fun TranslatorHomeLayout(
    mode: HomeMode,
    onModeChanged: (HomeMode) -> Unit,
    onOpenSettings: () -> Unit,
    conversationContent: @Composable (homeControls: @Composable () -> Unit) -> Unit,
    listeningContent: @Composable () -> Unit,
    textContent: @Composable (homeControls: @Composable () -> Unit) -> Unit,
) {
    val homeControls: @Composable () -> Unit = {
        TranslatorHomeControls(mode, onModeChanged, onOpenSettings)
    }
    when (mode) {
        HomeMode.Conversation -> conversationContent(homeControls)
        HomeMode.Listening -> Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Box(Modifier.align(Alignment.CenterHorizontally)) { homeControls() }
            Box(Modifier.weight(1f)) { listeningContent() }
        }
        HomeMode.Text -> textContent(homeControls)
    }
}

@Composable
private fun TranslatorHomeControls(
    mode: HomeMode,
    onModeChanged: (HomeMode) -> Unit,
    onOpenSettings: () -> Unit,
) {
    BoxWithConstraints(Modifier.widthIn(max = 680.dp).fillMaxWidth().testTag("home_controls")) {
        val compact = maxWidth <= 360.dp && LocalDensity.current.fontScale >= 1.5f
        if (compact) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                HomeModeSegments(mode, onModeChanged, compact, Modifier.fillMaxWidth())
                HomeSettingsButton(onOpenSettings, Modifier.align(Alignment.End))
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (maxWidth < 400.dp) 12.dp else 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HomeModeSegments(mode, onModeChanged, compact, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                HomeSettingsButton(onOpenSettings)
            }
        }
    }
}

@Composable
private fun HomeModeSegments(
    mode: HomeMode,
    onModeChanged: (HomeMode) -> Unit,
    compact: Boolean,
    modifier: Modifier,
) {
    val defaultPadding = SegmentedButtonDefaults.ContentPadding
    val padding = if (compact) PaddingValues(
        start = 8.dp,
        top = defaultPadding.calculateTopPadding(),
        end = 8.dp,
        bottom = defaultPadding.calculateBottomPadding(),
    ) else PaddingValues(horizontal = 4.dp)
    val row = if (compact) modifier else modifier.horizontalScroll(rememberScrollState())
    SingleChoiceSegmentedButtonRow(row.height(IntrinsicSize.Min)) {
        val segments: @Composable () -> Unit = {
            HomeMode.entries.forEachIndexed { index, tab ->
                SegmentedButton(
                    selected = mode == tab,
                    onClick = { onModeChanged(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index, HomeMode.entries.size),
                    modifier = Modifier.fillMaxHeight(),
                    contentPadding = padding,
                    icon = {},
                ) {
                    Text(
                        stringResource(tab.label),
                        modifier = if (compact) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max),
                        textAlign = TextAlign.Center,
                        maxLines = if (compact) Int.MAX_VALUE else 1,
                    )
                }
            }
        }
        if (compact) {
            segments()
        } else {
            // Keep each localized label intact and share only the spare width.
            Layout(content = segments) { buttons, constraints ->
                val overlap = SegmentedButtonDefaults.BorderWidth.roundToPx()
                val widths = IntArray(buttons.size) { buttons[it].maxIntrinsicWidth(constraints.maxHeight) }
                val naturalWidth = widths.sum() - overlap * (buttons.size - 1)
                val width = if (constraints.hasBoundedWidth) constraints.maxWidth else naturalWidth
                var spare = width - naturalWidth
                val places = buttons.mapIndexed { index, button ->
                    val extra = spare / (buttons.size - index)
                    spare -= extra
                    val size = widths[index] + extra
                    button.measure(constraints.copy(minWidth = size, maxWidth = size))
                }
                layout(width, places.maxOf { it.height }) {
                    var x = 0
                    places.forEach {
                        it.placeRelative(x, 0)
                        x += it.width - overlap
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSettingsButton(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val settingsLabel = stringResource(R.string.settings_title)
    IconButton(
        onClick = onOpenSettings,
        modifier = modifier
            .testTag("settings_button")
            .semantics { contentDescription = settingsLabel }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Text(text = "⚙", style = MaterialTheme.typography.titleLarge)
    }
}
