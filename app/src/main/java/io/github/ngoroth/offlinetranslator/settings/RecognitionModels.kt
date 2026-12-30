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
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import io.github.ngoroth.offlinetranslator.core.SpeechModelInstallState
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.ui.languageName
import io.github.ngoroth.offlinetranslator.ui.translationFailureLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private data class PackageAction(val model: SpeechModelStatus, val restore: Boolean)

private sealed interface PackageScreen {
    data object Closed : PackageScreen
    data object Loading : PackageScreen
    data class ListReady(val models: List<SpeechModelStatus>) : PackageScreen
    data class Confirm(val action: PackageAction) : PackageScreen
    data class Working(val action: PackageAction) : PackageScreen
    data class Failed(val action: PackageAction?, val message: Int) : PackageScreen
}

@Composable
internal fun RecognitionModels(
    enabled: Boolean,
    installed: suspend () -> List<SpeechModelStatus>,
    restore: suspend (String) -> Boolean,
    remove: suspend (String) -> Boolean,
) {
    var screen by remember { mutableStateOf<PackageScreen>(PackageScreen.Closed) }
    OutlinedButton({ screen = PackageScreen.Loading }, Modifier.fillMaxWidth().testTag("recognition_models"), enabled = enabled) {
        Text(stringResource(R.string.recognition_models))
    }
    val state = screen
    if (state == PackageScreen.Closed) return
    val context = LocalContext.current
    val models = (state as? PackageScreen.ListReady)?.models.orEmpty()
    val pending = when (state) {
        is PackageScreen.Confirm -> state.action
        is PackageScreen.Working -> state.action
        is PackageScreen.Failed -> state.action
        else -> null
    }
    val busy = state is PackageScreen.Working || state == PackageScreen.Loading
    val restoring = pending?.restore == true
    val cancellable = state is PackageScreen.Working && restoring
    if (busy) LaunchedEffect(state) {
        try {
            if (pending != null) {
                val id = pending.model.id
                check(if (restoring) restore(id) else remove(id))
                ensureActive()
                // A list-refresh failure must never repeat a completed removal.
                screen = PackageScreen.Loading
            } else {
                val updated = installed()
                ensureActive()
                screen = PackageScreen.ListReady(updated)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ensureActive()
            val label = when (failure) {
                is PreparationFailure.WifiRequired, is PreparationFailure.SpeechStorage -> translationFailureLabel(failure)
                else -> R.string.recognition_models_error
            }
            screen = PackageScreen.Failed(pending, label)
        }
    }
    fun dismiss() {
        if (pending == null || cancellable) screen = PackageScreen.Closed
        else if (!busy) screen = PackageScreen.Loading
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.recognition_models)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state is PackageScreen.Failed) Text(stringResource(state.message), color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (pending == null) {
                    val builtIn = TinyAsr.bundledLanguages.map { languageName(it) }.joinToString()
                    Text(stringResource(R.string.recognition_bundled, builtIn))
                    if (models.isNotEmpty()) {
                        val total = Formatter.formatShortFileSize(context, models.sumOf { it.sizeBytes })
                        Text(stringResource(R.string.recognition_total, total))
                    }
                    for (model in models) {
                        HorizontalDivider()
                        val names = model.languages.map { languageName(it) }.joinToString()
                        Text("$names · ${Formatter.formatShortFileSize(context, model.sizeBytes)}")
                        if (model.state == SpeechModelInstallState.ERROR) {
                            Text(stringResource(R.string.conversation_recognition_check_failed), color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(
                            { screen = PackageScreen.Confirm(PackageAction(model, restore = true)) },
                            Modifier.fillMaxWidth().testTag("restore_${model.id}"), enabled = enabled,
                        ) {
                            Text(stringResource(R.string.recognition_restore))
                        }
                        TextButton(
                            { screen = PackageScreen.Confirm(PackageAction(model, restore = false)) },
                            Modifier.fillMaxWidth().testTag("remove_${model.id}"), enabled = enabled,
                        ) {
                            Text(stringResource(R.string.recognition_remove))
                        }
                    }
                } else {
                    val prompt = if (restoring) R.string.recognition_restore_confirm else R.string.recognition_remove_confirm
                    Text(stringResource(prompt, pending.model.languages.map { languageName(it) }.joinToString()))
                }
            }
        },
        confirmButton = {
            if (pending != null) {
                TextButton({ screen = PackageScreen.Working(pending) }, Modifier.testTag(if (restoring) "confirm_restore" else "confirm_remove"), enabled = enabled && !busy) {
                    Text(stringResource(if (restoring) R.string.recognition_restore else R.string.recognition_remove))
                }
            } else if (state is PackageScreen.Failed) {
                TextButton({ screen = PackageScreen.Loading }, enabled = !busy) { Text(stringResource(R.string.retry_action)) }
            }
        },
        dismissButton = {
            TextButton(::dismiss, Modifier.testTag("dismiss_recognition_models"), enabled = !busy || pending == null || cancellable) {
                Text(stringResource(if (cancellable) android.R.string.cancel else R.string.close_action))
            }
        },
    )
}
