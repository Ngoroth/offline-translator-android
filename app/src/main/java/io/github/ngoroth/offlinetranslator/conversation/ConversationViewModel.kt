package io.github.ngoroth.offlinetranslator.conversation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.ConversationRuntimeOwner
import io.github.ngoroth.offlinetranslator.runtime.RuntimeOwnerController
import io.github.ngoroth.offlinetranslator.runtime.SpeechOutputUnavailableException
import io.github.ngoroth.offlinetranslator.speech.SystemConversationSpeechOutput
import io.github.ngoroth.offlinetranslator.speech.AndroidConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionDataInstallRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake

class ConversationViewModel(
    private val owner: ConversationRuntimeOwner,
    private val owners: RuntimeOwnerController,
    private val saveSpeechOutput: suspend (Boolean, () -> Boolean) -> Boolean,
    private val speechOutputProblem: () -> ConfigurationProblem? = { null },
    private val screenAwake: ScreenAwake? = null,
) : ViewModel() {
    val config = owner.config
    val hasCurrentOwner: Boolean get() = owners.isCurrent(owner)
    val models = owner.models
    private val pipeline = owner.pipeline
    val state = pipeline.state
    val modelStatuses = models.models
    val downloadPackages = models.downloadPackages
    val recognitionReadiness = owner.recognition.readinessState
    private val mutablePreparation = MutableStateFlow(ConversationPreparation.CHECKING)
    val preparation = mutablePreparation.asStateFlow()
    private val leasePreparation = owner.translation.preparation
    private val visibleTranslationPreparation = MutableStateFlow(leasePreparation.value)
    val translationPreparation = visibleTranslationPreparation.asStateFlow()
    private var translationRecovered = false
    private val translationRecoveryRequired: Boolean
        get() = state.value.translationRecoveryRequired && !translationRecovered
    private val updateCapability = owner.translation.artifactUpdate
    internal val artifactUpdate = updateCapability?.state
    private var artifactUpdateJob: Job? = null
    private var startPermissionPending = false
    internal val canUpdateArtifact: Boolean get() =
        !disposed && foreground && hasCurrentOwner && !startPermissionPending && !state.value.sessionActive && !pipeline.releaseFailed &&
            !readinessJob.isActive && preparationJob?.isCompleted != false && sessionAction?.isCompleted != false &&
            !speechOutputChanging.value && artifactUpdate?.value?.offerAvailable == true

    internal fun updateArtifact(isFresh: () -> Boolean = { true }) {
        val capability = updateCapability ?: return
        artifactUpdateJob = owners.tryUpdateArtifact(owner, viewModelScope, {
            canUpdateArtifact && isFresh()
        }) {
            try {
                withScreenAwake { capability.update() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!disposed && foreground && hasCurrentOwner) {
                    mutableReady.value = false
                    mutablePreparationFailure.value = failure as? TranslationFailure
                    mutablePreparation.value = ConversationPreparation.ERROR
                }
            }
        } ?: artifactUpdateJob
    }
    private val mutablePreparationFailure = MutableStateFlow<TranslationFailure?>(null)
    val preparationFailure = mutablePreparationFailure.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    val ready = mutableReady.asStateFlow()
    private val mutableOutputReadiness = MutableStateFlow<SpeechOutputReadiness?>(null)
    val outputReadiness = mutableOutputReadiness.asStateFlow()
    val speechOutputEnabled = pipeline.speechOutputEnabled
    private var savedSpeechOutputEnabled = speechOutputEnabled.value
    private val mutableSpeechOutputChanging = MutableStateFlow(false)
    val speechOutputChanging = mutableSpeechOutputChanging.asStateFlow()
    private val mutableSpeechOutputUnavailable = MutableStateFlow(false)
    val speechOutputUnavailable = mutableSpeechOutputUnavailable.asStateFlow()
    private val mutableSpeechOutputProblem = MutableStateFlow<ConfigurationProblem?>(null)
    val speechOutputConfigurationProblem = mutableSpeechOutputProblem.asStateFlow()
    private val mutableSpeechOutputSaveError = MutableStateFlow(false)
    val speechOutputSaveError = mutableSpeechOutputSaveError.asStateFlow()
    private var speechOutputJob: Job? = null

    fun toggleSpeechOutput() {
        if (disposed || !foreground || !hasCurrentOwner || owners.artifactUpdateReserved.value) return
        val enabling = !speechOutputEnabled.value
        if (enabling && (mutableSpeechOutputChanging.value || preparationJob?.isActive == true)) return
        val generation = pipeline.disableSpeechOutput()
        speechOutputJob?.cancel()
        readinessJob.cancel()
        mutableOutputReadiness.value = null
        mutableSpeechOutputUnavailable.value = false
        mutableSpeechOutputProblem.value = null
        mutableSpeechOutputSaveError.value = false
        mutableSpeechOutputChanging.value = true
        fun fresh() = !disposed && foreground && hasCurrentOwner && pipeline.isSpeechOutputRequestCurrent(generation)
        speechOutputJob = viewModelScope.launch {
            var savingPreference = true
            try {
                // A failed enable must also remain persistently off, even after an earlier failed mute save.
                if (!saveSpeechOutput(false, ::fresh)) {
                    if (fresh()) mutableSpeechOutputSaveError.value = true
                    return@launch
                }
                savingPreference = false
                savedSpeechOutputEnabled = false
                if (!fresh()) return@launch
                if (enabling) {
                    val problem = speechOutputProblem()
                    if (problem != null) {
                        mutableSpeechOutputProblem.value = problem
                        mutableSpeechOutputUnavailable.value = true
                        return@launch
                    }
                    // Only actual output initialization owns a demand, not preference persistence.
                    val ready = withScreenAwake {
                        pipeline.prepareSpeechOutput(generation) {
                            val output = owner.output
                            if (output is SystemConversationSpeechOutput) output.recheck() else output.readiness()
                        }
                    } ?: return@launch
                    if (!fresh()) return@launch
                    mutableOutputReadiness.value = ready
                    if (ready != SpeechOutputReadiness.READY) {
                        mutableSpeechOutputUnavailable.value = true
                        return@launch
                    }
                    savingPreference = true
                    if (!saveSpeechOutput(true, ::fresh)) {
                        if (fresh()) mutableSpeechOutputSaveError.value = true
                        return@launch
                    }
                    savingPreference = false
                    savedSpeechOutputEnabled = true
                    if (fresh()) pipeline.enableSpeechOutput(generation)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: SpeechOutputUnavailableException) {
                if (fresh()) {
                    mutableOutputReadiness.value = unavailable.readiness
                    mutableSpeechOutputUnavailable.value = true
                }
            } catch (invalid: InvalidConfigurationException) {
                if (fresh()) {
                    mutableSpeechOutputProblem.value = invalid.problem
                    mutableSpeechOutputUnavailable.value = true
                }
            } catch (_: Exception) {
                if (fresh()) {
                    if (savingPreference) mutableSpeechOutputSaveError.value = true
                    else if (enabling) {
                        mutableOutputReadiness.value = SpeechOutputReadiness.INITIALIZATION_FAILED
                        mutableSpeechOutputUnavailable.value = true
                    }
                }
            } finally {
                if (pipeline.isSpeechOutputRequestCurrent(generation)) {
                    mutableSpeechOutputChanging.value = false
                    if (fresh() && !state.value.sessionActive) refreshReadiness()
                }
            }
        }
    }
    /** A user action gets one fresh attestation under the shared owner gate, never a recheck. */
    suspend fun voiceDataEnginePackage(isFresh: () -> Boolean): String? {
        fun allowed() = !disposed && foreground && hasCurrentOwner && !owners.artifactUpdateReserved.value && isFresh() &&
            !state.value.sessionActive && preparationJob?.isActive != true && !readinessJob.isActive
        if (!allowed()) return null
        return owners.use(owner) {
            if (!allowed()) return@use null
            val output = owner.output as? SystemConversationSpeechOutput ?: return@use null
            val engine = output.voiceDataEnginePackage()
            currentCoroutineContext().ensureActive()
            if (allowed()) engine else null
        }
    }

    /** Attestation ends at the owner gate; the caller launches external consent only after this returns. */
    internal suspend fun recognitionDataInstallRequest(isFresh: () -> Boolean): AndroidRecognitionDataInstallRequest? {
        fun allowed() = !disposed && foreground && hasCurrentOwner && !owners.artifactUpdateReserved.value && isFresh() &&
            !state.value.sessionActive && preparationJob?.isActive != true && !readinessJob.isActive
        if (!allowed()) return null
        return owners.use(owner) {
            if (!allowed()) return@use null
            val recognition = owner.recognition as? AndroidConversationRecognitionEngine ?: return@use null
            val request = recognition.recognitionDataInstallRequest()
            currentCoroutineContext().ensureActive()
            if (allowed()) request else null
        }
    }
    private val mutablePermissionDenied = MutableStateFlow(false)
    val permissionDenied = mutablePermissionDenied.asStateFlow()
    private var foreground = true
    private var disposed = false
    private var preparationJob: Job? = null
    private var sessionAction: Job? = null
    private var cleanupJob: Deferred<Result<Unit>>? = null
    private var foregroundCleanup: Job? = null
    private val awakeOwner = screenAwake?.owner { !disposed && foreground && hasCurrentOwner }
    private var sessionDemand: ScreenAwake.Demand? = null
    private val ownershipObservation = viewModelScope.launch {
        combine(owners.ownershipVersion, owners.teardownFailed) { _, _ -> Unit }.collect {
            screenAwake?.refresh()
        }
    }
    private var readinessJob: Job = checkReadiness(prepareLocal = true)

    private fun checkReadiness(recheckSystem: Boolean = false, prepareLocal: Boolean = false) = viewModelScope.launch {
        try {
            foregroundCleanup?.join()
            currentCoroutineContext().ensureActive()
            if (disposed || !foreground || !hasCurrentOwner) return@launch
            val ready = owners.use(owner) { withScreenAwake { resourcesReady(recheckSystem, prepareLocal) } } ?: false
            currentCoroutineContext().ensureActive()
            mutableReady.value = ready && !disposed && foreground && hasCurrentOwner
            if (!disposed && foreground && hasCurrentOwner && mutablePreparation.value == ConversationPreparation.TRANSLATION) {
                mutablePreparation.value = ConversationPreparation.IDLE
            }
        } catch (cancelled: CancellationException) {
            if (!disposed && foreground && hasCurrentOwner && readinessJob === currentCoroutineContext()[Job] &&
                preparationJob?.isActive != true && leasePreparation.value.phase == TranslationPreparationPhase.MISSING) {
                mutableReady.value = false
                mutablePreparationFailure.value = leasePreparation.value.lastFailure
                mutablePreparation.value = ConversationPreparation.IDLE
            }
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (!disposed && foreground && hasCurrentOwner) {
                mutableReady.value = false
                mutablePreparationFailure.value = failure as? TranslationFailure
                mutablePreparation.value = ConversationPreparation.ERROR
            }
        } finally {
            if (!disposed && foreground && hasCurrentOwner && readinessJob === currentCoroutineContext()[Job] &&
                preparationJob?.isActive != true && mutablePreparation.value == ConversationPreparation.CHECKING) {
                mutablePreparation.value = ConversationPreparation.IDLE
            }
        }
    }

    fun recheckReadiness() {
        if (!speechOutputEnabled.value && speechOutputUnavailable.value) toggleSpeechOutput()
        else refreshReadiness(recheckSystem = true)
    }

    private fun refreshReadiness(recheckSystem: Boolean = false) {
        if (disposed || !foreground || !hasCurrentOwner || owners.artifactUpdateReserved.value || state.value.sessionActive ||
            preparationJob?.isActive == true || readinessJob.isActive || translationRecoveryRequired) return
        mutableReady.value = false
        mutablePreparation.value = ConversationPreparation.CHECKING
        readinessJob = checkReadiness(recheckSystem)
    }
    private val readinessObservation = viewModelScope.launch {
        state.collect { current ->
            if (current.sessionActive) {
                if (sessionDemand == null) sessionDemand = awakeOwner?.acquire()
            } else {
                sessionDemand?.close()
                sessionDemand = null
            }
            if (pipeline.releaseFailed) {
                mutableReady.value = false
                if (current.failure == ConversationFailure.PLAYBACK_FAILED || current.failure == ConversationFailure.MODELS_MISSING) cleanup()
            } else if (translationRecoveryRequired && !disposed && foreground && hasCurrentOwner) {
                // Local preparation may fail without changing the lease's last published phase.
                mutableReady.value = false
                mutablePreparationFailure.value = leasePreparation.value.lastFailure ?: current.translationFailure
                mutablePreparation.value = ConversationPreparation.ERROR
            } else if (current.failure == ConversationFailure.MODELS_MISSING || current.failure == ConversationFailure.PLAYBACK_FAILED) {
                mutableReady.value = false
                refreshReadiness()
            }
        }
    }
    private val recognitionObservation = viewModelScope.launch {
        recognitionReadiness.collect { readiness ->
            if (readiness != SpeechRecognitionReadiness.READY) {
                mutableReady.value = false
                if (state.value.sessionActive) stop()
            }
        }
    }

    private val translationObservation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
        combine(leasePreparation, pipeline.translationInProgress) { _, _ -> Unit }.collect {
            // A queued failure can already have recovered. Read both live values, not the emissions.
            val current = leasePreparation.value
            val failure = current.lastFailure
            if (current.phase == TranslationPreparationPhase.FAILED && pipeline.translationInProgress.value &&
                (failure is TranslationFailure.InputLimit || failure is TranslationFailure.TokenLimit ||
                    failure is TranslationFailure.OutputLimit)) return@collect
            if (disposed || !hasCurrentOwner || current != leasePreparation.value) return@collect
            visibleTranslationPreparation.value = current
            if (!foreground) return@collect
            // Preparation progress is not an eviction signal.
            if ((current.phase == TranslationPreparationPhase.MISSING || current.phase == TranslationPreparationPhase.FAILED) &&
                (mutableReady.value || state.value.sessionActive ||
                    (current.phase == TranslationPreparationPhase.FAILED && !readinessJob.isActive &&
                        preparationJob?.isActive != true))) {
                mutableReady.value = false
                readinessJob.cancel()
                preparationJob?.cancel()
                mutablePreparationFailure.value = current.lastFailure
                mutablePreparation.value = if (current.lastFailure != null) ConversationPreparation.ERROR
                    else ConversationPreparation.IDLE
                if (state.value.sessionActive) stop()
            }
        }
    }

    /** Explicit recovery may prepare output resources without enabling them or blocking silent Start. */
    fun prepareLanguages() {
        if (disposed || !foreground || !hasCurrentOwner || owners.artifactUpdateReserved.value || preparationJob?.isActive == true ||
            speechOutputChanging.value || state.value.sessionActive || pipeline.releaseFailed) return
        val recoveringSpeechOutput = config.speechOutputBackend == SpeechOutputBackend.PIPER &&
            !speechOutputEnabled.value && speechOutputUnavailable.value &&
            speechOutputConfigurationProblem.value == null
        mutableReady.value = false
        mutablePreparation.value = ConversationPreparation.INSTALLING
        mutablePreparationFailure.value = null
        preparationJob = viewModelScope.launch {
            readinessJob.cancelAndJoin()
            try {
                val ready = owners.use(owner) { withScreenAwake {
                    models.install(speechOutputEnabled.value || recoveringSpeechOutput)
                    currentCoroutineContext().ensureActive()
                    if (recoveringSpeechOutput) {
                        mutableOutputReadiness.value = pipeline.checkSpeechOutputForEnable() ?: mutableOutputReadiness.value
                        mutableSpeechOutputUnavailable.value = mutableOutputReadiness.value != SpeechOutputReadiness.READY
                    }
                    mutablePreparation.value = ConversationPreparation.TRANSLATION
                    val translationReady = owner.translation.prepare() == ModelAvailability.READY
                    when (recognitionReadiness.value) {
                        SpeechRecognitionReadiness.SCHEDULED,
                        SpeechRecognitionReadiness.DOWNLOADING,
                        SpeechRecognitionReadiness.DOWNLOAD_FAILED -> {
                            // Preserve the explicit download outcome until the user or foreground re-entry rechecks.
                            if (speechOutputEnabled.value) mutableOutputReadiness.value = pipeline.checkSpeechOutput()
                            false
                        }
                        else -> translationReady && resourcesReady()
                    }
                } } ?: return@launch
                currentCoroutineContext().ensureActive()
                if (disposed || !foreground || !hasCurrentOwner) return@launch
                if (ready) translationRecovered = state.value.translationRecoveryRequired
                mutableReady.value = ready
                mutablePreparation.value = if (ready && (!recoveringSpeechOutput || !speechOutputUnavailable.value))
                    ConversationPreparation.IDLE else ConversationPreparation.ERROR
            } catch (cancelled: CancellationException) {
                if (!disposed && foreground && hasCurrentOwner && preparationJob === currentCoroutineContext()[Job] &&
                    !readinessJob.isActive && leasePreparation.value.phase == TranslationPreparationPhase.MISSING) {
                    mutableReady.value = false
                    mutablePreparationFailure.value = leasePreparation.value.lastFailure
                    mutablePreparation.value = ConversationPreparation.IDLE
                }
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (disposed || !foreground || !hasCurrentOwner) return@launch
                if (pipeline.releaseFailed) {
                    cleanup()
                    return@launch
                }
                mutableReady.value = if (recoveringSpeechOutput && !translationRecoveryRequired) {
                    try {
                        owners.use(owner) { resourcesReady() } == true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (pipeline.releaseFailed) cleanup()
                        false
                    }
                } else false
                currentCoroutineContext().ensureActive()
                if (disposed || !foreground || !hasCurrentOwner) return@launch
                mutablePreparationFailure.value = failure as? TranslationFailure
                mutablePreparation.value = ConversationPreparation.ERROR
            }
        }
    }

    fun permissionDenied() {
        if (disposed || !foreground || !hasCurrentOwner || owners.artifactUpdateReserved.value) return
        mutablePermissionDenied.value = true
        stop()
    }

    private val startResourcesReady: Boolean get() =
        ready.value && !pipeline.releaseFailed && !translationRecoveryRequired && leasePreparation.value.phase == TranslationPreparationPhase.READY &&
            recognitionReadiness.value == SpeechRecognitionReadiness.READY

    internal val canStart: Boolean get() =
        !disposed && foreground && hasCurrentOwner && !startPermissionPending &&
            !owners.artifactUpdateReserved.value && startResourcesReady &&
            preparationJob?.isActive != true && sessionAction?.isActive != true && !state.value.sessionActive

    internal fun beginStartPermissionRequest(): Boolean {
        if (!canStart) return false
        startPermissionPending = true
        return true
    }

    internal fun completeStartPermissionRequest(granted: Boolean, isFresh: Boolean) {
        if (!startPermissionPending) return
        startPermissionPending = false
        if (!isFresh || !canStart) return
        if (granted) start() else permissionDenied()
    }

    fun start() {
        if (!canStart) return
        mutablePermissionDenied.value = false
        sessionAction = viewModelScope.launch {
            try {
                owners.use(owner) {
                    if (!startResourcesReady) return@use
                    translationRecovered = false
                    sessionDemand?.close()
                    sessionDemand = awakeOwner?.acquire()
                    try { pipeline.start() } finally {
                        if (!state.value.sessionActive) {
                            sessionDemand?.close()
                            sessionDemand = null
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                cleanup()
            }
        }
    }

    fun stop() {
        if (disposed) return
        sessionAction?.cancel()
        if (speechOutputEnabled.value != savedSpeechOutputEnabled) mutableSpeechOutputSaveError.value = true
        speechOutputJob?.cancel()
        mutableSpeechOutputChanging.value = false
        pipeline.interruptCurrent()
        sessionAction = viewModelScope.launch {
            try {
                if (pipeline.stop().isFailure) cleanup()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                cleanup()
            }
        }
    }

    fun enterForeground() {
        if (disposed || foreground) return
        foreground = true
        mutableReady.value = false
        mutablePreparation.value = ConversationPreparation.CHECKING
        readinessJob = checkReadiness(prepareLocal = true)
    }

    fun leaveForeground() {
        if (disposed) return
        foreground = false
        startPermissionPending = false
        awakeOwner?.clear()
        sessionDemand = null
        mutableReady.value = false
        if (speechOutputEnabled.value != savedSpeechOutputEnabled) mutableSpeechOutputSaveError.value = true
        speechOutputJob?.cancel()
        mutableSpeechOutputChanging.value = false
        val checking = readinessJob
        val preparing = preparationJob
        val previousAction = sessionAction
        val updating = artifactUpdateJob
        updating?.cancel()
        checking.cancel()
        preparing?.cancel()
        previousAction?.cancel()
        pipeline.interruptCurrent()
        val barrier = viewModelScope.launch {
            withContext(NonCancellable) {
                try {
                    previousAction?.join()
                    checking.join()
                    preparing?.join()
                    updating?.join()
                    if (pipeline.clear().isFailure) cleanup()
                    if (config.speechRecognitionService != null) {
                        (owner.recognition as? AndroidConversationRecognitionEngine)?.leaveForegroundAndJoin()
                    }
                } catch (_: Throwable) {
                    cleanup()
                }
            }
        }
        foregroundCleanup = barrier
        sessionAction = barrier
    }

    private suspend fun resourcesReady(recheckSystem: Boolean = false, prepareLocal: Boolean = false): Boolean {
        pipeline.throwIfReleaseFailed()
        // A provider with an update offer must establish local translation identity
        // even when unavailable speech resources prevent Start.
        val localTranslation = if (prepareLocal && updateCapability != null) {
            try { Result.success(prepareLocalTranslation()) }
            catch (failure: TranslationFailure) { Result.failure(failure) }
        } else null
        val required = speechOutputEnabled.value
        val output = if (!required) null else pipeline.checkSpeechOutput {
            if (recheckSystem && owner.output is SystemConversationSpeechOutput) owner.output.recheck()
            else owner.output.readiness()
        }
        val stillRequired = speechOutputEnabled.value
        if (required == stillRequired) {
            mutableOutputReadiness.value = if (required || speechOutputUnavailable.value) output ?: mutableOutputReadiness.value else null
        }
        val speechReady = owner.models.isConversationReady(stillRequired) &&
            (!stillRequired || output == SpeechOutputReadiness.READY)
        if (localTranslation != null) return localTranslation.getOrThrow() && speechReady
        if (!speechReady) return false
        if (prepareLocal) return prepareLocalTranslation()
        return owner.translation.modelAvailability() == ModelAvailability.READY &&
            leasePreparation.value.phase == TranslationPreparationPhase.READY
    }

    private suspend fun prepareLocalTranslation(): Boolean {
        currentCoroutineContext().ensureActive()
        if (disposed || !foreground || !hasCurrentOwner) return false
        mutablePreparationFailure.value = null
        mutablePreparation.value = ConversationPreparation.TRANSLATION
        return owner.translation.prepareLocal() == ModelAvailability.READY
    }

    /** One cleanup result survives route cancellation and propagates actual native teardown errors. */
    fun dispose() { cleanup() }

    suspend fun disposeAndJoin() { cleanup().await().getOrThrow() }

    @Synchronized
    private fun cleanup(): Deferred<Result<Unit>> {
        cleanupJob?.let { return it }
        disposed = true
        foreground = false
        startPermissionPending = false
        awakeOwner?.close()
        sessionDemand = null
        mutableReady.value = false
        val action = sessionAction
        val preparing = preparationJob
        val outputAction = speechOutputJob
        val updating = artifactUpdateJob
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val result = cleanupScope.async(start = CoroutineStart.LAZY) {
            readinessJob.join()
            readinessObservation.join()
            recognitionObservation.join()
            translationObservation.join()
            ownershipObservation.join()
            preparing?.join()
            action?.join()
            outputAction?.join()
            updating?.join()
            runCatching { owners.release(owner) }
        }
        cleanupJob = result
        result.invokeOnCompletion { cleanupScope.cancel() }
        pipeline.interruptCurrent()
        action?.cancel()
        outputAction?.cancel()
        readinessJob.cancel()
        readinessObservation.cancel()
        recognitionObservation.cancel()
        translationObservation.cancel()
        ownershipObservation.cancel()
        preparing?.cancel()
        updating?.cancel()
        result.start()
        return result
    }

    private suspend fun <T> withScreenAwake(action: suspend () -> T): T {
        val demand = awakeOwner?.acquire()
        try { return action() } finally { demand?.close() }
    }

    override fun onCleared() { dispose() }
}
