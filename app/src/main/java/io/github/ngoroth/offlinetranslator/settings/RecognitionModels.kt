package io.github.ngoroth.offlinetranslator.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.ui.languageName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RecognitionModels(
    enabled: Boolean,
    installed: suspend () -> List<SpeechModelStatus>,
    remove: suspend (String) -> Boolean,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton({ open = true }, Modifier.fillMaxWidth().testTag("recognition_models"), enabled = enabled) {
        Text(stringResource(R.string.recognition_models))
    }
    if (!open) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<SpeechModelStatus>()) }
    var selected by remember { mutableStateOf<SpeechModelStatus?>(null) }
    suspend fun refresh(id: String? = null) {
        busy = true
        failed = false
        try {
            if (id != null) check(remove(id))
            selected = null
            models = installed()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(Unit) { refresh() }
    fun dismiss() {
        if (!busy) {
            if (selected != null) selected = null else open = false
            failed = false
        }
    }
    val pending = selected
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.recognition_models)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (failed) Text(stringResource(R.string.recognition_models_error), color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (pending == null) {
                    val builtIn = TinyAsr.bundledLanguages.map { languageName(it) }.joinToString()
                    Text(stringResource(R.string.recognition_bundled, builtIn))
                    for (model in models) {
                        TextButton({ selected = model }, Modifier.fillMaxWidth().testTag("remove_${model.id}"), enabled = !busy && enabled) {
                            val names = model.languages.map { languageName(it) }.joinToString()
                            Text("$names · ${Formatter.formatShortFileSize(context, model.sizeBytes)} · ${stringResource(R.string.recognition_remove)}")
                        }
                    }
                } else {
                    Text(stringResource(R.string.recognition_remove_confirm, pending.languages.map { languageName(it) }.joinToString()))
                }
            }
        },
        confirmButton = {
            if (pending != null) {
                TextButton({ scope.launch { refresh(pending.id) } }, Modifier.testTag("confirm_remove"), enabled = enabled && !busy) {
                    Text(stringResource(R.string.recognition_remove))
                }
            } else if (failed) {
                TextButton({ scope.launch { refresh() } }, enabled = !busy) { Text(stringResource(R.string.retry_action)) }
            }
        },
        dismissButton = {
            TextButton(::dismiss, enabled = !busy) { Text(stringResource(R.string.close_action)) }
        },
    )
}
