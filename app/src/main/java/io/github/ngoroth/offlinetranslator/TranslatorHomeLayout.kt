package io.github.ngoroth.offlinetranslator

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class HomeMode(val label: Int) {
    Conversation(R.string.mode_conversation), Listening(R.string.mode_listening), Text(R.string.mode_text),
}

@Composable
internal fun TranslatorHomeLayout(
    mode: HomeMode,
    onModeChanged: (HomeMode) -> Unit,
    onOpenSettings: () -> Unit,
    conversationContent: @Composable () -> Unit,
    listeningContent: @Composable () -> Unit,
    textContent: @Composable (homeControls: @Composable () -> Unit) -> Unit,
) {
    val homeControls: @Composable () -> Unit = {
        TranslatorHomeControls(mode, onModeChanged, onOpenSettings)
    }
    Column(Modifier.fillMaxSize().then(if (mode != HomeMode.Text) Modifier.statusBarsPadding() else Modifier)) {
        if (mode != HomeMode.Text) {
            Box(Modifier.align(Alignment.CenterHorizontally)) { homeControls() }
            Box(Modifier.weight(1f)) { if (mode == HomeMode.Listening) listeningContent() else conversationContent() }
        } else {
            textContent(homeControls)
        }
    }
}

@Composable
private fun TranslatorHomeControls(
    mode: HomeMode,
    onModeChanged: (HomeMode) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val settingsLabel = stringResource(R.string.settings_title)
    Row(
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("home_controls"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
            HomeMode.entries.forEachIndexed { index, tab ->
                SegmentedButton(selected = mode == tab, onClick = { onModeChanged(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index, HomeMode.entries.size),
                    icon = {},
                ) { Text(stringResource(tab.label), maxLines = 2) }
            }
        }
        Spacer(Modifier.width(8.dp))
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .testTag("settings_button")
                .semantics { contentDescription = settingsLabel }
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Text(text = "⚙", style = MaterialTheme.typography.titleLarge)
        }
    }
}
