package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.runtime.*
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.*
import io.github.ngoroth.offlinetranslator.speech.AndroidConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionDataInstallRequest
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Mounted screen only; no saved state or Activity reference. Revocation precedes asynchronous release. */
internal class ListeningViewModel(private val runtime: AppRuntime, private val fresh: () -> Boolean) {
    var owner by mutableStateOf<ListeningRuntimeOwner?>(null); private set
    private var confirmed by mutableStateOf(false)
    val ready get() = confirmed && owner?.translation?.preparation?.value?.phase == TranslationPreparationPhase.READY
    var checked by mutableStateOf(false); private set
    var speechReady by mutableStateOf(false); private set
    var installing by mutableStateOf(false); private set
    var working by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    private var revoked = false
    private var operation: Job? = null
    private fun current() = !revoked && fresh()
    fun available() = current() && owner?.let(runtime.owners::isCurrent) == true

    suspend fun open(settings: AppSettings, factory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine,
        create: suspend (AppSettings, (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine, () -> Boolean) -> ListeningRuntimeOwner?) {
        try {
            while (current()) {
                val version = runtime.owners.ownershipVersion.value
                if (settings.listeningLanguagePair == null) {
                    if (runtime.updateListeningLanguagePair(null, null, ::current)) return
                } else {
                    val opened = create(settings, factory, ::current)
                    if (opened != null) {
                        if (!current()) { runtime.release(opened); return }
                        owner = opened
                        checkReady(false)
                        return
                    }
                }
                if (!current() || runtime.owners.teardownFailed.value) return
                runtime.owners.ownershipVersion.first { it != version }
            }
        } catch (e: CancellationException) { throw e }
        catch (failure: Exception) {
            android.util.Log.e("Listening", "Could not open Listening", failure)
            if (current()) error = R.string.error_preparation_failed
        }
    }

    private fun action(block: suspend (ListeningRuntimeOwner) -> Unit) {
        val selected = owner ?: return
        if (!available() || working) return
        working = true
        error = null
        operation = runtime.scope.launch {
            try { runtime.owners.use(selected) { if (available()) block(selected) } }
            catch (e: CancellationException) {
                if (available()) { confirmed = false; error = R.string.conversation_recognition_check_failed }
                throw e
            } catch (failure: Exception) {
                android.util.Log.e("Listening", "Listening operation failed", failure)
                if (available()) { confirmed = false; error = R.string.error_preparation_failed }
            }
            finally { working = false }
        }
    }

    fun checkReady(install: Boolean) = action { selected ->
        if (selected.isBusy) return@action
        confirmed = false
        checked = false
        installing = install
        try {
            if (install) selected.models.install()
            speechReady = selected.models.isReady(selected.pair)
            val translation = if (install) selected.translation.prepare() else selected.translation.prepareLocal()
            checked = true
            confirmed = available() && speechReady && translation == ModelAvailability.READY
        } finally { installing = false }
    }

    fun start() = action { selected ->
        if (!ready || selected.isBusy) return@action
        selected.recognition?.prepare()
        currentCoroutineContext().ensureActive()
        if (available() && !selected.pipeline.start(selected.pair)) confirmed = false
    }
    fun stop() = action { it.pipeline.stop() }
    fun installer(launch: (AndroidRecognitionDataInstallRequest) -> Boolean) = action { selected ->
        if (selected.isBusy) return@action
        val service = selected.recognition as? AndroidConversationRecognitionEngine ?: return@action
        val request = service.recognitionDataInstallRequest()
        currentCoroutineContext().ensureActive()
        if (available() && (request == null || !launch(request))) error = R.string.conversation_recognition_install_error
    }

    fun revoke(): SpeechPipelineState? {
        revoked = true
        operation?.cancel()
        val selected = owner ?: return null
        owner = null
        val snapshot = selected.pipeline.state.value
        selected.interrupt()
        runtime.scope.launch { runCatching { runtime.release(selected) } } // controller retains actual teardown failure
        return snapshot.retainedListeningHistory()
    }
}

internal fun SpeechPipelineState.retainedListeningHistory() = copy(
    sessionActive = false,
    captureActive = false,
    phase = SpeechPipelinePhase.READY,
    listeningDraft = null,
    transcripts = transcripts.filter { it.status == SpeechTranscriptStatus.COMPLETE || it.status == SpeechTranscriptStatus.ERROR },
)
