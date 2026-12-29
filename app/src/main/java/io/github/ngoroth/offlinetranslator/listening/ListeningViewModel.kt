package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.runtime.*
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.*
import io.github.ngoroth.offlinetranslator.speech.AndroidConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionDataInstallRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Mounted screen only; no saved state or Activity reference. Revocation precedes asynchronous release. */
internal class ListeningViewModel(private val runtime: AppRuntime, private val fresh: () -> Boolean) {
    var owner by mutableStateOf<ListeningRuntimeOwner?>(null); private set
    private var confirmed by mutableStateOf(false)
    val ready get() = confirmed && owner?.translation?.preparation?.value?.phase == TranslationPreparationPhase.READY &&
        owner?.serviceReadiness?.let { it.value == SpeechRecognitionReadiness.READY } != false
    var checked by mutableStateOf(false); private set
    var speechReady by mutableStateOf(false); private set
    var installing by mutableStateOf(false); private set
    var working by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    private var revoked = false
    private var operation: Job? = null
    private var cleanup: Deferred<Result<Unit>>? = null
    @Volatile private var retained: SpeechPipelineState? = null
    val transition = RuntimeOwnerTransition(runtime.owners)
    private fun current() = !revoked && fresh()
    fun available() = current() && owner?.let(runtime.owners::isCurrent) == true

    suspend fun open(settings: AppSettings, factory: ListeningCaptureRequest,
        create: suspend (AppSettings, ListeningCaptureRequest, () -> Boolean) -> ListeningRuntimeOwner?) {
        if (settings.listeningLanguagePair == null) {
            try {
                while (current()) {
                    val version = runtime.owners.ownershipVersion.value
                    if (runtime.updateListeningLanguagePair(null, null, ::current)) return
                    if (!runtime.owners.awaitRelease(version, ::current)) break
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { android.util.Log.e("Listening", "Could not seed Listening", failure) }
            currentCoroutineContext().ensureActive()
            if (current()) error = R.string.error_preparation_failed
            return
        }
        transition.open(
            isFresh = ::current,
            create = {
                var opened: ListeningRuntimeOwner? = null
                while (current()) {
                    val version = runtime.owners.ownershipVersion.value
                    opened = create(settings, factory, ::current)
                    if (opened != null || !runtime.owners.awaitRelease(version, ::current)) break
                }
                opened
            },
            publish = { opened ->
                opened.onRevoked = { retained = it.retainedListeningHistory() }
                owner = opened
                checkReady(false)
            },
            unavailable = { error = R.string.error_preparation_failed },
        )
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
            } catch (_: PreparationFailure.WifiRequired) {
                if (available()) { confirmed = false; checked = true; error = R.string.error_wifi_required }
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
    suspend fun finishForSettings() {
        val selected = owner ?: return
        // A Start may be preparing recognition, or a user Stop may already be flushing.
        if (ready || selected.isBusy) operation?.join()
        if (!available() || !selected.pipeline.state.value.sessionActive) return
        if (selected.pipeline.state.value.captureActive) {
            stop()
            operation?.join()
        }
        selected.pipeline.state.first { !it.sessionActive }
    }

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
        selected.onRevoked = null
        cleanup = runtime.scope.async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { runtime.release(selected) }
        }
        return retained ?: snapshot.retainedListeningHistory()
    }

    suspend fun awaitRelease() { cleanup?.await()?.getOrThrow() }
}

internal fun SpeechPipelineState.retainedListeningHistory() = copy(
    sessionActive = false,
    captureActive = false,
    phase = SpeechPipelinePhase.READY,
    listeningDraft = null,
    transcripts = transcripts.filter { it.status == SpeechTranscriptStatus.COMPLETE || it.status == SpeechTranscriptStatus.ERROR },
)
