package io.github.ngoroth.offlinetranslator.conversation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import io.github.ngoroth.offlinetranslator.runtime.ConversationDelegateDecorators
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionDataInstaller
import kotlinx.coroutines.*
import kotlin.coroutines.coroutineContext
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake


@Composable
internal fun ConversationRoute(
    captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine =
        AppRuntime.get(LocalContext.current).conversationCaptureFactory,
    homeControls: @Composable () -> Unit,
    onLanguageTransitionChanged: (Boolean) -> Unit = {},
    onOpenText: () -> Unit = {},
    onOpenAdvancedSettings: () -> Unit = {},
    screenAwake: ScreenAwake? = null,
    isActiveSurface: () -> Boolean = { true },
    surfaceVersion: () -> Long = { 0L },
    delegateDecorators: ConversationDelegateDecorators? = null,
) {
    val context = LocalContext.current
    val runtime = remember(context.applicationContext) { AppRuntime.get(context.applicationContext) }
    val settingsState by runtime.settings.state.collectAsStateWithLifecycle()
    val settings = settingsState.settings ?: AppSettings()
    val loaded = !settingsState.loading && !settingsState.loadError && settingsState.settings != null
    val conversationProblem = remember(settings) { runtime.conversationProblems(settings).firstOrNull() }
    val structuralSettings = remember(settings) { settings.copy(speechOutputEnabled = true) }
    val config = remember(structuralSettings) { runCatching { structuralSettings.conversationConfig() }.getOrNull() }
    val descriptor = remember(settings.translationEngineId) { runtime.registry.descriptors.firstOrNull { it.id == settings.translationEngineId } }
    val coverage = remember(settings) { runtime.conversationLanguageCoverage(settings) }
    val teardownFailed by runtime.owners.teardownFailed.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val ownershipVersion by runtime.owners.ownershipVersion.collectAsStateWithLifecycle()
    val artifactUpdating by runtime.owners.artifactUpdateReserved.collectAsStateWithLifecycle()
    val ownerBusy by runtime.owners.busy.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val transitionCallback by rememberUpdatedState(onLanguageTransitionChanged)
    val activeSurface by rememberUpdatedState(isActiveSurface)
    val currentSurfaceVersion by rememberUpdatedState(surfaceVersion)
    fun captureSurface() = ConversationSurfaceRequest({ activeSurface() }, { currentSurfaceVersion() })
    var viewModel by remember { mutableStateOf<ConversationViewModel?>(null) }
    var changing by remember { mutableStateOf(false) }
    var guardedCreation by remember { mutableStateOf(false) }
    var languageError by remember { mutableStateOf<ConversationLanguageChangeError?>(null) }
    var failedOpenConfig by remember { mutableStateOf<ConversationSessionConfig?>(null) }
    var installError by remember { mutableStateOf(false) }
    var recognitionInstallError by remember { mutableStateOf(false) }
    var installRequest by remember { mutableStateOf<Any?>(null) }
    var installJob by remember { mutableStateOf<Job?>(null) }
    var pendingStart by remember { mutableStateOf<ConversationViewModel?>(null) }
    var pendingStartSurface by remember { mutableStateOf<ConversationSurfaceRequest?>(null) }
    var transitionJob by remember { mutableStateOf<Job?>(null) }
    var mounted by remember { mutableStateOf(true) }
    var speechOutputSaving by remember { mutableStateOf(false) }
    var speechOutputSaveError by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

    LaunchedEffect(config, conversationProblem, loaded, changing, teardownFailed, foreground, captureFactory, ownershipVersion) {
        if (changing || !foreground) return@LaunchedEffect
        if (!loaded || config == null || conversationProblem != null || teardownFailed) {
            val old = viewModel
            viewModel = null
            try {
                old?.disposeAndJoin()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                languageError = ConversationLanguageChangeError.TEARDOWN
            }
            return@LaunchedEffect
        }
        val latestSettings = runtime.settings.state.value.settings ?: return@LaunchedEffect
        if (!runtime.matches(latestSettings, config)) return@LaunchedEffect
        if (languageError == ConversationLanguageChangeError.OPEN && failedOpenConfig == config) return@LaunchedEffect
        if (viewModel?.let { runtime.matches(latestSettings, it.config) && it.hasCurrentOwner } == true) return@LaunchedEffect
        val old = viewModel
        viewModel = null
        try {
            old?.disposeAndJoin()
            coroutineContext.ensureActive()
            val currentSettings = runtime.settings.state.value.settings ?: return@LaunchedEffect
            if (!runtime.matches(currentSettings, config)) return@LaunchedEffect
            val owner = if (guardedCreation) runtime.createConversationOwnerIfUnowned(config, delegateDecorators, captureFactory)
                else runtime.createConversationOwner(config, delegateDecorators, captureFactory)
            if (owner != null) {
                guardedCreation = true
                viewModel = ConversationViewModel(owner, runtime.owners,
                    saveSpeechOutput = { enabled, fresh -> runtime.saveSpeechOutput(owner, enabled, fresh) },
                    speechOutputProblem = { runtime.speechOutputProblem(owner.config) }, screenAwake = screenAwake)
                if (languageError == ConversationLanguageChangeError.OPEN) languageError = null
            } else {
                val currentSettings = runtime.settings.state.value.settings ?: return@LaunchedEffect
                if (!runtime.matches(currentSettings, config)) return@LaunchedEffect
                failedOpenConfig = config
                languageError = ConversationLanguageChangeError.OPEN
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!runtime.owners.teardownFailed.value) {
                val currentSettings = runtime.settings.state.value.settings ?: return@LaunchedEffect
                if (!runtime.matches(currentSettings, config)) return@LaunchedEffect
            }
            languageError = if (runtime.owners.teardownFailed.value) ConversationLanguageChangeError.TEARDOWN else ConversationLanguageChangeError.OPEN
            if (languageError == ConversationLanguageChangeError.OPEN) failedOpenConfig = config
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            mounted = false
            pendingStart = null
            installRequest = null
            installJob?.cancel()
            transitionJob?.cancel()
            viewModel?.dispose()
            viewModel = null
            transitionCallback(false)
        }
    }
    fun isFresh(vm: ConversationViewModel): Boolean {
        val latest = runtime.settings.state.value
        return activeSurface() && mounted && foreground && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            !changing && !runtime.owners.teardownFailed.value && viewModel === vm && vm.hasCurrentOwner &&
            !latest.loading && !latest.loadError && latest.settings?.let { runtime.matches(it, vm.config) } == true
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val requested = pendingStart
        val requestSurface = pendingStartSurface
        pendingStartSurface = null
        pendingStart = null
        if (requested != null && requestSurface != null) {
            requestSurface.completePermission(
                requested,
                granted = granted && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                routeIsFresh = { isFresh(requested) && installRequest == null },
            )
        }
    }
    val currentVm = viewModel
    DisposableEffect(lifecycleOwner, currentVm) {
        if (foreground) currentVm?.enterForeground()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { foreground = true; currentVm?.enterForeground() }
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    installRequest = null
                    installJob?.cancel()
                    transitionJob?.cancel()
                    currentVm?.leaveForeground()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            installRequest = null
            installJob?.cancel()
            currentVm?.leaveForeground()
        }
    }
    val selectPair: (LanguagePair) -> Unit = select@{ selected ->
        val latest = runtime.settings.state.value.settings ?: return@select
        val vm = viewModel
        val preparing = vm?.preparation?.value in setOf(ConversationPreparation.CHECKING, ConversationPreparation.INSTALLING, ConversationPreparation.TRANSLATION)
        if (!mounted || !loaded || !foreground || changing || teardownFailed || preparing ||
            runtime.owners.artifactUpdateReserved.value || latest.languagePair != settings.languagePair ||
            selected == latest.languagePair || selected.source == selected.target ||
            LanguageCatalog.find(selected.source) == null || LanguageCatalog.find(selected.target) == null ||
            (vm != null && (!vm.hasCurrentOwner || !runtime.matches(latest, vm.config)))) return@select
        guardedCreation = true
        changing = true
        languageError = null
        installError = false
        recognitionInstallError = false
        installRequest = null
        installJob?.cancel()
        transitionCallback(true)
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { vm?.disposeAndJoin() }
                if (viewModel === vm) viewModel = null
                coroutineContext.ensureActive()
                if (!mounted || !foreground) return@launch
                if (!runtime.updateLanguagePair(latest.languagePair, selected)) languageError = ConversationLanguageChangeError.SAVE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (mounted) languageError = if (runtime.owners.teardownFailed.value) ConversationLanguageChangeError.TEARDOWN else ConversationLanguageChangeError.SAVE
            } finally {
                if (viewModel === vm) viewModel = null
                if (mounted) { changing = false; transitionCallback(false) }
            }
        }
    }
    val shown = currentVm?.takeIf { runtime.matches(settings, it.config) && it.hasCurrentOwner }
    val artifactUpdate = if (descriptor?.let { runtime.registry.supportsArtifactUpdate(it.id) } == true) {
        shown?.takeIf { foreground }?.artifactUpdate?.collectAsStateWithLifecycle()?.value ?: TranslationArtifactUpdateState()
    } else null
    val state = shown?.state?.collectAsStateWithLifecycle()?.value ?: ConversationState()
    val statuses = shown?.modelStatuses?.collectAsStateWithLifecycle()?.value ?: emptyList()
    val downloadPackages = shown?.downloadPackages?.collectAsStateWithLifecycle()?.value ?: emptyList()
    val preparation = shown?.preparation?.collectAsStateWithLifecycle()?.value
        ?: if (conversationProblem != null) ConversationPreparation.IDLE else ConversationPreparation.CHECKING
    val ready = shown?.ready?.collectAsStateWithLifecycle()?.value ?: false
    val permissionDenied = shown?.permissionDenied?.collectAsStateWithLifecycle()?.value ?: false
    val outputReadiness = shown?.outputReadiness?.collectAsStateWithLifecycle()?.value
    val recognitionReadiness = shown?.recognitionReadiness?.collectAsStateWithLifecycle()?.value
    val translationPreparation = shown?.translationPreparation?.collectAsStateWithLifecycle()?.value
    val preparationFailure = shown?.preparationFailure?.collectAsStateWithLifecycle()?.value
    val speechOutputEnabled = shown?.speechOutputEnabled?.collectAsStateWithLifecycle()?.value ?: settings.speechOutputEnabled
    val speechOutputChanging = shown?.speechOutputChanging?.collectAsStateWithLifecycle()?.value ?: speechOutputSaving
    val speechOutputUnavailable = shown?.speechOutputUnavailable?.collectAsStateWithLifecycle()?.value ?: false
    val speechOutputProblem = shown?.speechOutputConfigurationProblem?.collectAsStateWithLifecycle()?.value
    val outputSaveError = shown?.speechOutputSaveError?.collectAsStateWithLifecycle()?.value ?: speechOutputSaveError
    val localRecognitionEligible = remember(settings) {
        settings.speechRecognitionBackend == SpeechRecognitionBackend.SYSTEM_OFFLINE &&
            runtime.conversationProblems(settings.copy(speechRecognitionBackend = SpeechRecognitionBackend.WHISPER)).isEmpty()
    }
    ConversationScreen(
        homeControls = homeControls,
        state = state, models = statuses, downloadPackages = downloadPackages, preparation = preparation,
        ready = ready && installRequest == null && !changing && !teardownFailed, permissionDenied = permissionDenied,
        ownerAvailable = shown != null,
        translationPreparation = translationPreparation, preparationFailure = preparationFailure,
        speechOutputEnabled = speechOutputEnabled,
        speechOutputChanging = speechOutputChanging || changing || !foreground || teardownFailed || !loaded,
        speechOutputUnavailable = speechOutputUnavailable,
        speechOutputProblem = speechOutputProblem,
        speechOutputSaveError = outputSaveError,
        onToggleSpeechOutput = toggle@{
            if (!mounted || !foreground || changing || teardownFailed || !loaded || runtime.owners.artifactUpdateReserved.value) return@toggle
            if (shown != null) {
                shown.toggleSpeechOutput()
            } else if (settings.speechOutputEnabled && !speechOutputSaving) {
                // Output-only validation can prevent owner creation; the escape mute still persists.
                speechOutputSaving = true
                speechOutputSaveError = false
                scope.launch {
                    try {
                        val saved = runtime.saveSpeechOutput(null, false) {
                            mounted && foreground && !changing &&
                                runtime.settings.state.value.settings?.copy(speechOutputEnabled = true) == structuralSettings
                        }
                        if (mounted) speechOutputSaveError = !saved
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (mounted) speechOutputSaveError = true
                    } finally { if (mounted) speechOutputSaving = false }
                }
            }
        },
        onPrepare = {
            if (shown != null && isFresh(shown) && installRequest == null && pendingStart == null &&
                !runtime.owners.artifactUpdateReserved.value) shown.prepareLanguages()
        },
        onSessionAction = {
            if (shown?.state?.value?.sessionActive == true) shown.stop()
            else if (shown != null && isFresh(shown) && shown.canStart && installRequest == null && pendingStart == null) {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    shown.start()
                } else if (shown.beginStartPermissionRequest()) {
                    pendingStart = shown
                    pendingStartSurface = captureSurface()
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        provider = descriptor, configurationProblem = conversationProblem,
        pair = settings.languagePair, conversationCoverage = coverage,
        languageSelectionEnabled = loaded && foreground && !changing && !teardownFailed,
        languageChanging = changing,
        languageChangeError = if (teardownFailed) ConversationLanguageChangeError.TEARDOWN else languageError,
        onPairSelected = selectPair, onOpenText = {
            if (mounted && foreground && !changing && !runtime.owners.artifactUpdateReserved.value) onOpenText()
        },
        systemRecognition = settings.speechRecognitionBackend == SpeechRecognitionBackend.SYSTEM_OFFLINE,
        recognitionReadiness = recognitionReadiness,
        speechRecognitionService = settings.speechRecognitionService,
        canChooseLocalRecognition = localRecognitionEligible,
        onOpenAdvancedSettings = open@{
            val latest = runtime.settings.state.value.settings ?: return@open
            if (mounted && foreground && !changing && !runtime.owners.busy.value && !teardownFailed &&
                latest == settings && (latest.speechRecognitionBackend == SpeechRecognitionBackend.SYSTEM_OFFLINE ||
                    speechOutputUnavailable || conversationProblem == ConfigurationProblem.UNSUPPORTED_VOICE)) {
                onOpenAdvancedSettings()
            }
        },
        systemOutput = settings.speechOutputBackend == SpeechOutputBackend.SYSTEM_OFFLINE,
        canInstallRecognitionData = shown != null && settings.speechRecognitionBackend == SpeechRecognitionBackend.SYSTEM_OFFLINE &&
            settings.speechRecognitionService != null &&
            recognitionReadiness in setOf(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL, SpeechRecognitionReadiness.SCHEDULED) &&
            installRequest == null && pendingStart == null && foreground && !changing && !teardownFailed &&
            preparation in setOf(ConversationPreparation.IDLE, ConversationPreparation.ERROR) && !state.sessionActive,
        recognitionInstallError = recognitionInstallError,
        onInstallRecognitionData = install@{
            val requested = shown ?: return@install
            val initialSettings = runtime.settings.state.value.settings ?: return@install
            val initialOwnership = runtime.owners.ownershipVersion.value
            val requestSurface = captureSurface()
            fun fresh(): Boolean {
                val latest = runtime.settings.state.value
                if (initialSettings.speechRecognitionBackend != SpeechRecognitionBackend.SYSTEM_OFFLINE) return false
                return requestSurface.isCurrent() && mounted && foreground && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    viewModel === requested && requested.hasCurrentOwner && !changing &&
                    !runtime.owners.artifactUpdateReserved.value &&
                    !runtime.owners.teardownFailed.value && !latest.loading && !latest.loadError &&
                    latest.settings == initialSettings && runtime.matches(initialSettings, requested.config) &&
                    runtime.owners.ownershipVersion.value == initialOwnership
            }
            if (installRequest != null || pendingStart != null || runtime.owners.busy.value || !fresh() || requested.state.value.sessionActive ||
                requested.preparation.value !in setOf(ConversationPreparation.IDLE, ConversationPreparation.ERROR)) return@install
            val token = Any()
            installRequest = token
            recognitionInstallError = false
            installJob = scope.launch {
                try {
                    requestSurface.launchSpeechInstall(
                        routeIsFresh = { installRequest === token && fresh() },
                        attest = requested::recognitionDataInstallRequest,
                        launch = { recognitionInstallError = !AndroidRecognitionDataInstaller(context).install(it) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (installRequest === token && fresh()) recognitionInstallError = true
                } finally {
                    if (installRequest === token) installRequest = null
                }
            }
        },
        outputReadiness = outputReadiness, installError = installError,
        canInstallVoiceData = shown != null && outputReadiness == SpeechOutputReadiness.MISSING_LOCAL_VOICE &&
            installRequest == null && pendingStart == null && foreground && !changing &&
            !teardownFailed && (preparation == ConversationPreparation.IDLE || preparation == ConversationPreparation.ERROR) && !state.sessionActive,
        onInstallVoiceData = install@{
            val requested = shown ?: return@install
            val initialSettings = runtime.settings.state.value.settings ?: return@install
            val initialOwnership = runtime.owners.ownershipVersion.value
            val requestSurface = captureSurface()
            fun fresh(): Boolean {
                val latest = runtime.settings.state.value
                return requestSurface.isCurrent() && mounted && foreground && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    viewModel === requested && requested.hasCurrentOwner && !changing &&
                    !runtime.owners.artifactUpdateReserved.value &&
                    !runtime.owners.teardownFailed.value && !latest.loading && !latest.loadError &&
                    latest.settings == initialSettings && runtime.matches(initialSettings, requested.config) &&
                    runtime.owners.ownershipVersion.value == initialOwnership
            }
            if (installRequest != null || pendingStart != null || runtime.owners.busy.value || !fresh() ||
                requested.outputReadiness.value != SpeechOutputReadiness.MISSING_LOCAL_VOICE || requested.state.value.sessionActive ||
                (requested.preparation.value != ConversationPreparation.IDLE && requested.preparation.value != ConversationPreparation.ERROR)) return@install
            val token = Any()
            installRequest = token
            installError = false
            installJob = scope.launch {
                try {
                    requestSurface.launchSpeechInstall(
                        routeIsFresh = { installRequest === token && fresh() },
                        attest = requested::voiceDataEnginePackage,
                        launch = { installError = !installSystemVoiceData(context, it) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (installRequest === token && fresh()) installError = true
                } finally {
                    if (installRequest === token) installRequest = null
                }
            }
        },
        onRecheck = {
            val latest = runtime.settings.state.value.settings
            if (installRequest == null && shown != null && latest != null && shown.hasCurrentOwner && runtime.matches(latest, shown.config) &&
                foreground && !changing && !teardownFailed && !runtime.owners.artifactUpdateReserved.value) {
                installError = false
                recognitionInstallError = false
                shown.recheckReadiness()
            }
        },
        artifactUpdate = artifactUpdate,
        artifactUpdating = artifactUpdating,
        artifactUpdateEnabled = !ownerBusy && installRequest == null && pendingStart == null && foreground && activeSurface(),
        onUpdateArtifact = {
            if (shown != null) shown.updateArtifact {
                isFresh(shown) && installRequest == null && pendingStart == null
            }
        },
    )
}

/** A deferred speech action cannot become current again after another Home surface took over. */
internal class ConversationSurfaceRequest(
    private val isActive: () -> Boolean,
    private val version: () -> Long,
) {
    private val requested = version()
    fun isCurrent(): Boolean = isActive() && version() == requested

    fun completePermission(model: ConversationViewModel, granted: Boolean, routeIsFresh: () -> Boolean) {
        model.completeStartPermissionRequest(granted, isFresh = isCurrent() && routeIsFresh())
    }

    /** External consent starts only after the attestation owner gate has unwound. */
    suspend fun <T> launchSpeechInstall(
        routeIsFresh: () -> Boolean,
        attest: suspend (() -> Boolean) -> T,
        launch: (T) -> Unit,
    ) {
        fun fresh() = isCurrent() && routeIsFresh()
        if (!fresh()) return
        val request = attest(::fresh)
        coroutineContext.ensureActive()
        if (fresh()) launch(request)
    }
}
