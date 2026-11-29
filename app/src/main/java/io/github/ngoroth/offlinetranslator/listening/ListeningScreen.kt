package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.ui.LanguagePairControls
import io.github.ngoroth.offlinetranslator.ui.languageName
import io.github.ngoroth.offlinetranslator.ui.ProviderAttribution
import kotlinx.coroutines.launch

@Composable
internal fun ListeningPreparation(checked: Boolean, speechReady: Boolean, installing: Boolean, recognition: SpeechRecognitionReadiness?,
    translation: TranslationPreparationState?, packages: List<SpeechModelStatus>) {
    val transfer = if (installing) packages.firstOrNull { it.state == SpeechModelInstallState.DOWNLOADING || it.state == SpeechModelInstallState.VERIFYING } else null
    if (transfer != null) {
        val verifying = transfer.state == SpeechModelInstallState.VERIFYING
        io.github.ngoroth.offlinetranslator.ui.PreparationProgress(stringResource(if (verifying) R.string.speech_verifying else R.string.speech_downloading),
            if (verifying) null else transfer.downloadedBytes.toDouble(), if (verifying) null else transfer.sizeBytes.toDouble())
    } else if (!checked && translation?.phase in listOf(null, TranslationPreparationPhase.MISSING, TranslationPreparationPhase.READY)) {
        Text(stringResource(R.string.conversation_checking))
    } else {
        if (checked && !speechReady && recognition == SpeechRecognitionReadiness.READY) {
            Text(stringResource(R.string.model_vad_silero) + ": " + stringResource(R.string.model_prepare_hint))
        }
        if (translation != null && translation.phase != TranslationPreparationPhase.READY) io.github.ngoroth.offlinetranslator.ui.TranslationPreparation(translation)
    }
}

@Composable
internal fun ListeningScreen(pair: LanguagePair, state: SpeechPipelineState, ready: Boolean, editable: Boolean,
    canStop: Boolean, onPair: (LanguagePair) -> Unit, onAction: () -> Unit, provider: TranslationProviderDescriptor? = null,
    details: @Composable () -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    val rows = remember(state.transcripts) { state.transcripts.filter { it.status == SpeechTranscriptStatus.COMPLETE || it.status == SpeechTranscriptStatus.ERROR } }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollBackward }.collect { (scrolling, away) ->
            if (scrolling || !away) follow = !away
        }
    }
    LaunchedEffect(rows.lastOrNull()?.id) { if (follow && rows.isNotEmpty()) list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.sessionActive) Row(Modifier.widthIn(max = 680.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.listening_source) + ": " + languageName(pair.source), Modifier.weight(1f).testTag("listening_source"), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.listening_target) + ": " + languageName(pair.target), Modifier.weight(1f).testTag("listening_target"), style = MaterialTheme.typography.labelMedium)
        }
        LazyColumn(state = list, reverseLayout = true, modifier = Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth().testTag("listening_feed"),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top)) {
            items(rows.size, key = { rows[rows.lastIndex - it].id }) { i ->
                val row = rows[rows.lastIndex - i]
                Text(row.translation ?: stringResource(R.string.listening_gap), Modifier.fillMaxWidth().testTag("listening_row_${row.id}").padding(vertical = 4.dp))
            }
            if (provider?.attribution?.isNotBlank() == true) item(key = "attribution") { ProviderAttribution(provider) }
            if (!state.sessionActive) item(key = "controls") {
                Column {
                    LanguagePairControls(pair, editable, stringResource(R.string.listening_source), stringResource(R.string.listening_target),
                        "listening_source", "listening_target", "listening_swap", onPair, showLabels = true)
                    details()
                }
            }
        }
        if (!follow && rows.isNotEmpty()) TextButton(onClick = { follow = true; scope.launch { list.scrollToItem(0) } },
            modifier = Modifier.testTag("listening_latest")) { Text(stringResource(R.string.listening_latest)) }
        if (state.droppedSegments > 0) Text(stringResource(R.string.listening_gap))
        Row(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (state.captureActive) R.string.listening_microphone else R.string.conversation_capture_off),
                Modifier.weight(1f).testTag("listening_microphone"))
            Button(onClick = onAction, enabled = if (state.sessionActive) canStop else ready,
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening_action")) {
                Text(stringResource(if (state.sessionActive) R.string.listening_stop else R.string.conversation_start_short))
            }
        }
    }
}
