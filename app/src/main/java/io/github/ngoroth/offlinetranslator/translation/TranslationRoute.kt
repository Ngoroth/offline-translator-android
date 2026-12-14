package io.github.ngoroth.offlinetranslator.translation

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import kotlinx.coroutines.*
import io.github.ngoroth.offlinetranslator.runtime.RuntimeOwnerTransition
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake

@Composable
fun TranslationRoute(
    homeControls: @Composable () -> Unit,
    onLanguageTransitionChanged: (Boolean) -> Unit = {},
    screenAwake: ScreenAwake? = null,
    isActiveSurface: () -> Boolean = { true },
    surfaceVersion: () -> Long = { 0L },
) {
    val context = LocalContext.current
    val runtime = remember(context.applicationContext) { AppRuntime.get(context.applicationContext) }
    val settingsState by runtime.settings.state.collectAsStateWithLifecycle()
    val settings = settingsState.settings ?: AppSettings()
    val loaded = !settingsState.loading && !settingsState.loadError && settingsState.settings != null
    val problem = remember(settings) { runtime.textProblems(settings).firstOrNull() }
    val config = remember(settings) { settings.textConfig() }
    val descriptor = remember(settings.translationEngineId) { runtime.registry.descriptors.firstOrNull { it.id == settings.translationEngineId } }
    val teardownFailed by runtime.owners.teardownFailed.collectAsStateWithLifecycle()
    val ownershipVersion by runtime.owners.ownershipVersion.collectAsStateWithLifecycle()
    val artifactUpdating by runtime.owners.artifactUpdateReserved.collectAsStateWithLifecycle()
    val ownerBusy by runtime.owners.busy.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val transitionCallback by rememberUpdatedState(onLanguageTransitionChanged)
    val activeSurface by rememberUpdatedState(isActiveSurface)
    val currentVersion by rememberUpdatedState(surfaceVersion)
    val generation = currentVersion()
    var foregroundGeneration by remember { mutableLongStateOf(0L) }
    val openingGeneration = foregroundGeneration
    val transition = remember(runtime) { RuntimeOwnerTransition(runtime.owners) }
    var viewModel by remember { mutableStateOf<TranslationViewModel?>(null) }
    var input by remember { mutableStateOf("") }
    var inputTooLong by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var languageError by remember { mutableStateOf<TranslationLanguageChangeError?>(null) }
    var failedOpenConfig by remember { mutableStateOf<TextRuntimeConfig?>(null) }
    var transitionJob by remember { mutableStateOf<Job?>(null) }
    var mounted by remember { mutableStateOf(true) }
    var foreground by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

    fun active() = mounted && foreground && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        activeSurface() && currentVersion() == generation && openingGeneration == foregroundGeneration
    fun current() = runtime.isFresh(::active) { it.textConfig() == config }

    LaunchedEffect(config, problem, loaded, changing, teardownFailed, foreground, ownershipVersion, activeSurface(),
        generation, openingGeneration) {
        if (changing || !active()) return@LaunchedEffect
        if (!loaded || problem != null || teardownFailed) {
            val old = viewModel
            viewModel = null
            try {
                old?.disposeAndJoin()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                languageError = TranslationLanguageChangeError.TEARDOWN
            }
            return@LaunchedEffect
        }
        if (languageError == TranslationLanguageChangeError.OPEN && failedOpenConfig == config) return@LaunchedEffect
        if (viewModel?.let { it.config == config && it.hasCurrentOwner } == true) return@LaunchedEffect
        val old = viewModel
        transition.open(
            isFresh = ::current,
            dispose = { viewModel = null; old?.disposeAndJoin() },
            create = { observed -> runtime.openTextOwner(config, observed, ::active) },
            publish = { owner ->
                viewModel = TranslationViewModel(owner, runtime.owners, descriptor,
                    initialInput = input, initialInputTooLong = inputTooLong, screenAwake = screenAwake)
                if (languageError == TranslationLanguageChangeError.OPEN) languageError = null
            },
            unavailable = { failedOpenConfig = config; languageError = TranslationLanguageChangeError.OPEN },
        )
    }
    DisposableEffect(Unit) {
        onDispose {
            mounted = false
            transitionJob?.cancel()
            viewModel?.dispose()
            viewModel = null
            transitionCallback(false)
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
                    foregroundGeneration++
                    transitionJob?.cancel()
                    currentVm?.leaveForeground()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); currentVm?.leaveForeground() }
    }
    val selectPair: (LanguagePair) -> Unit = select@{ selected ->
        val vm = viewModel
        if (!current() || changing || !runtime.canSelectPair(config.pair, selected) ||
            (vm != null && (!vm.hasCurrentOwner || vm.config != config ||
                vm.state.value.isPreparing || vm.state.value.modelStatus in setOf(ModelUiStatus.DOWNLOADING,
                    ModelUiStatus.VERIFYING, ModelUiStatus.LOADING, ModelUiStatus.CHECKING)))) return@select
        input = vm?.state?.value?.input ?: input
        inputTooLong = vm?.state?.value?.inputTooLong ?: inputTooLong
        changing = true
        languageError = null
        transitionCallback(true)
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                transition.changeLanguagePair(
                    isFresh = ::current,
                    dispose = { vm?.disposeAndJoin() },
                    save = { runtime.updateLanguagePair(config.pair, selected, ::current) },
                    saveFailed = { languageError = TranslationLanguageChangeError.SAVE },
                )
            } finally {
                if (viewModel === vm) viewModel = null
                if (mounted) { changing = false; transitionCallback(false) }
            }
        }
    }
    val shown = currentVm?.takeIf { it.config == config && it.hasCurrentOwner }
    fun isFresh(vm: TranslationViewModel) = !changing && viewModel === vm && vm.hasCurrentOwner && current()
    val artifactUpdate = if (descriptor?.let { runtime.registry.supportsArtifactUpdate(it.id) } == true) {
        shown?.takeIf { foreground }?.artifactUpdate?.collectAsStateWithLifecycle()?.value ?: TranslationArtifactUpdateState()
    } else null
    val state = shown?.state?.collectAsStateWithLifecycle()?.value ?: TranslationUiState(
        direction = settings.languagePair, input = input, inputTooLong = inputTooLong,
        modelStatus = ModelUiStatus.CHECKING,
        provider = descriptor, configurationProblem = problem,
    )
    TranslationScreen(
        state = state,
        homeControls = homeControls,
        ownerAvailable = shown != null,
        onInputChanged = { value ->
            if (shown != null) {
                shown.updateInput(value)
                input = shown.state.value.input
                inputTooLong = shown.state.value.inputTooLong
            } else if (value.length > TranslationEngine.MAX_INPUT_CHARACTERS) {
                inputTooLong = true
            } else if (value != input) {
                input = value
                inputTooLong = false
            }
        },
        onPairSelected = selectPair,
        onPrepare = { if (shown != null && isFresh(shown) && !runtime.owners.artifactUpdateReserved.value) shown.prepare() },
        onTranslate = { if (shown != null && isFresh(shown) && !runtime.owners.artifactUpdateReserved.value) shown.translate() },
        onRetry = { if (shown != null && isFresh(shown) && !runtime.owners.artifactUpdateReserved.value) shown.retry() },
        provider = descriptor, configurationProblem = problem,
        languageSelectionEnabled = loaded && foreground && !teardownFailed,
        languageChanging = changing,
        languageChangeError = if (teardownFailed) TranslationLanguageChangeError.TEARDOWN else languageError,
        artifactUpdate = artifactUpdate,
        artifactUpdating = artifactUpdating,
        artifactUpdateEnabled = !ownerBusy && active() && !changing,
        onUpdateArtifact = {
            if (shown != null) shown.updateArtifact { isFresh(shown) }
        },
    )
}
