package io.github.ngoroth.offlinetranslator.listening

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.conversation.recognitionReadinessLabel
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import io.github.ngoroth.offlinetranslator.runtime.ListeningRuntimeOwner
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionDataInstaller
import io.github.ngoroth.offlinetranslator.runtime.ListeningCaptureRequest
import io.github.ngoroth.offlinetranslator.ui.*
import kotlinx.coroutines.*

@Composable
internal fun ListeningRoute(runtime: AppRuntime, captureFactory: ListeningCaptureRequest,
    screenAwake: ScreenAwake?, visible: Boolean, isActiveSurface: () -> Boolean,
    onLanguageTransitionChanged: (Boolean) -> Unit, onOpenSettings: () -> Unit,
    settingsRequested: Boolean = false, onSettingsReady: () -> Unit = {}, onCancelSettings: () -> Unit = {},
    createOwner: suspend (AppSettings, ListeningCaptureRequest, () -> Boolean) -> ListeningRuntimeOwner? =
        { settings, request, fresh -> runtime.createListeningOwner(settings, request, fresh) },
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val loaded by runtime.settings.state.collectAsStateWithLifecycle()
    val settings = loaded.settings ?: return
    val pair = settings.listeningLanguagePair ?: settings.languagePair
    val problem = remember(settings, captureFactory) { runtime.listeningProblem(settings, captureFactory) }
    val scope = rememberCoroutineScope()
    val active by rememberUpdatedState(isActiveSurface)
    val transition by rememberUpdatedState(onLanguageTransitionChanged)
    var mounted by remember { mutableStateOf(true) }
    var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var changing by remember { mutableStateOf(false) }
    var transitionJob by remember { mutableStateOf<Job?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var foregroundGeneration by remember { mutableLongStateOf(0L) }
    val generation = foregroundGeneration
    var retained by remember(pair) { mutableStateOf(SpeechPipelineState()) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<ListeningViewModel?>(null) }
    val failed by runtime.owners.teardownFailed.collectAsStateWithLifecycle()
    fun fresh() = runtime.isFresh(
        { mounted && active() && foreground && generation == foregroundGeneration &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        { it == settings },
    )
    val vm = remember(settings, generation, visible, attempt) { ListeningViewModel(runtime) { fresh() && !changing } }
    fun revoke() {
        pending = null
        vm.revoke()?.let { if (it.transcripts.isNotEmpty() || it.droppedSegments > 0) retained = it }
    }
    DisposableEffect(Unit) { onDispose { mounted = false; transition(false) } }
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    foregroundGeneration++
                    transitionJob?.cancel()
                    revoke()
                }
                Lifecycle.Event.ON_START -> foreground = true
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); revoke() }
    }
    LaunchedEffect(vm, foreground, changing, failed, loaded.loading, loaded.loadError) {
        if (visible && !changing && fresh() && vm.owner == null && vm.error == null &&
            (problem == null || settings.listeningLanguagePair == null)) vm.open(settings, captureFactory, createOwner)
    }
    val owner = vm.owner
    val version by runtime.owners.ownershipVersion.collectAsStateWithLifecycle()
    LaunchedEffect(vm, owner, version) {
        if (owner != null && fresh() && !changing && !runtime.owners.isCurrent(owner)) {
            revoke()
            attempt++
        }
    }
    val state = owner?.pipeline?.state?.collectAsStateWithLifecycle()?.value
    // Keep the current owner and its language pair until Stop drains accepted speech.
    // Leaving the surface or backgrounding still revokes it immediately.
    LaunchedEffect(settingsRequested, vm, foreground) {
        if (!settingsRequested || !foreground) return@LaunchedEffect
        pending = null
        vm.finishForSettings()
        if (mounted && active() && foreground) onSettingsReady()
    }
    if (settingsRequested && foreground) {
        // Don't flash a dialog for idle sessions. Cancel only the navigation, not the pipeline.
        var showProgress by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(350); showProgress = true }
        if (showProgress) {
            AlertDialog(
                onDismissRequest = onCancelSettings,
                title = { Text(stringResource(R.string.settings_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.listening_finishing_translation))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                },
                confirmButton = {
                    TextButton(onClick = onCancelSettings) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        }
    }
    val shown = if (state == null || !state.sessionActive && state.transcripts.isEmpty() && state.error == null) retained else state
    val provider = runtime.registry.descriptors.firstOrNull { it.id == settings.translationEngineId }
    val update = owner?.translation?.artifactUpdate?.state?.collectAsStateWithLifecycle()?.value
    val activeProvider = if (update == null) provider else update.activeProvider
    // A new session replaces the entire feed. Settings and owner changes do not.
    var historyProvider by remember { mutableStateOf<TranslationProviderDescriptor?>(null) }
    val displayedProvider = if (shown.transcripts.isNotEmpty()) historyProvider else activeProvider
    fun start() {
        notice = null
        retained = SpeechPipelineState()
        historyProvider = activeProvider
        vm.start()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val requested = pending
        pending = null
        if (!settingsRequested && requested === vm && fresh() && vm.available() && vm.ready) {
            if (granted && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                start()
            } else notice = R.string.listening_permission
        }
    }
    val editable = visible && !settingsRequested && foreground && !failed && !changing && !vm.working && pending == null && !shown.sessionActive && settings.listeningLanguagePair != null
    val awake = remember(vm, screenAwake) { screenAwake?.owner(vm::available) }
    DisposableEffect(awake) { onDispose { awake?.close() } }
    DisposableEffect(awake, shown.sessionActive, vm.working) {
        val demand = if (shown.sessionActive || vm.working) awake?.acquire() else null
        onDispose { demand?.close() }
    }
    val preparation = owner?.translation?.preparation?.collectAsStateWithLifecycle()?.value
    val recognition = owner?.recognition?.readinessState?.collectAsStateWithLifecycle()?.value
    ListeningScreen(pair, shown, ready = editable && vm.available() && vm.ready, editable = editable,
        listeningDraftEpoch = owner?.translation?.listeningDraftEpoch,
        canStop = !settingsRequested && vm.available() && !vm.working && shown.captureActive,
        onPair = select@{ selected ->
            if (!editable || !fresh() || changing || vm.working || owner?.isBusy == true ||
                owner != null && !vm.available() || !runtime.canSelectPair(pair, selected)) return@select
            changing = true; transition(true); notice = null
            transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    vm.transition.changeLanguagePair(
                        isFresh = ::fresh,
                        dispose = { attempt++; revoke(); vm.awaitRelease() },
                        save = { runtime.updateListeningLanguagePair(pair, selected, ::fresh) },
                        saveFailed = { notice = R.string.conversation_language_save_error },
                    )
                } finally {
                    if (mounted) { changing = false; transition(false) }
                }
            }
        }, onAction = action@{
            if (settingsRequested || !fresh() || !vm.available() || vm.working || changing) return@action
            if (owner?.isBusy == true) { vm.stop(); return@action }
            if (!vm.ready || pending != null) return@action
            notice = null
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                start()
            } else { pending = vm; permission.launch(Manifest.permission.RECORD_AUDIO) }
        }, provider = displayedProvider) {
        TranslatorHelp(false, provider, activeProvider = displayedProvider, listening = true)
        problem?.let { Text(configurationProblemMessage(it), color = MaterialTheme.colorScheme.error) }
        val error = if (failed) R.string.language_pair_teardown_error else notice ?: vm.error ?: state?.error?.let {
            when (it.stage) {
                SpeechFailureStage.CAPTURE -> if (it.reason == SpeechFailureReason.PERMISSION_DENIED) R.string.listening_permission else R.string.conversation_failure_capture
                SpeechFailureStage.MODELS -> R.string.conversation_failure_models
                else -> R.string.listening_interrupted
            }
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (!failed && problem == null && owner == null && vm.error != null) TextButton({ attempt++ }) { Text(stringResource(R.string.retry_action)) }
        if (owner != null && !vm.ready) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val packages = owner.downloadPackages.collectAsStateWithLifecycle().value
                    ListeningPreparation(vm.checked, vm.speechReady, vm.installing, recognition, preparation, packages)
                    if (vm.checked && preparation?.phase == TranslationPreparationPhase.MISSING && provider != null) {
                        Text(stringResource(if (provider.id == "tencent") R.string.tencent_model_download_hint else R.string.mozilla_model_download_hint))
                    }
                    if ((vm.checked || vm.installing) && recognition != null && recognition != SpeechRecognitionReadiness.READY) {
                        Text(stringResource(recognitionReadinessLabel(recognition, settings.speechRecognitionService != null)))
                    }
                    if (vm.checked || vm.error != null) {
                        Button({ vm.checkReady(true) }, enabled = editable,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.conversation_prepare))
                        }
                    }
                    TextButton({ vm.checkReady(false) }, enabled = editable) { Text(stringResource(R.string.retry_action)) }
                    if (settings.speechRecognitionBackend == SpeechRecognitionBackend.SYSTEM_OFFLINE) {
                        if (vm.checked && settings.speechRecognitionService != null &&
                            recognition in listOf(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL, SpeechRecognitionReadiness.SCHEDULED)
                        ) {
                            TextButton({ vm.installer(AndroidRecognitionDataInstaller(context)::install) }, enabled = editable) {
                                Text(stringResource(R.string.conversation_install_recognition_data))
                            }
                        }
                        TextButton(onOpenSettings, enabled = editable) { Text(stringResource(R.string.conversation_recognition_settings_action)) }
                    }
                }
            }
        }
    }
}
