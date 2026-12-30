package io.github.ngoroth.offlinetranslator

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import io.github.ngoroth.offlinetranslator.ui.AppTheme
import io.github.ngoroth.offlinetranslator.ui.InterfaceLanguage
import io.github.ngoroth.offlinetranslator.ui.LocalTranslationLanguages
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.ngoroth.offlinetranslator.conversation.ConversationRoute
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import io.github.ngoroth.offlinetranslator.runtime.ListeningCaptureRequest
import io.github.ngoroth.offlinetranslator.runtime.ConversationDelegateDecorators
import io.github.ngoroth.offlinetranslator.core.ConversationSessionConfig
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.settings.SettingsSheet
import io.github.ngoroth.offlinetranslator.settings.SettingsViewModel
import io.github.ngoroth.offlinetranslator.settings.TranslationSetupGate
import io.github.ngoroth.offlinetranslator.translation.TranslationRoute
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake

@Composable
internal fun TranslatorHome(
    captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine =
        AppRuntime.get(LocalContext.current).conversationCaptureFactory,
    screenAwake: ScreenAwake? = null,
    listeningCaptureFactory: ListeningCaptureRequest =
        AppRuntime.get(LocalContext.current).listeningCaptureFactory,
    delegateDecorators: ConversationDelegateDecorators? = null,
    appTheme: AppTheme = AppTheme.SYSTEM,
    onAppThemeSelected: (AppTheme) -> Unit = {},
) {
    val context = LocalContext.current
    val runtime = remember(context) { AppRuntime.get(context) }
    val settingsVm: SettingsViewModel = viewModel {
        SettingsViewModel(
            repository = runtime.settings,
            canEdit = runtime.editable,
            validate = { draft ->
                val latest = runtime.loadedSettings()
                val selected = latest?.let { runtime.registry.selectTranslator(it, draft.translationEngineId) }
                runtime.validationProblems(draft.copy(languagePair = selected?.languagePair ?: draft.languagePair))
            },
            completeSetup = runtime::completeTranslationSetup,
            persist = runtime::applySettings,
            persistReset = runtime::resetSettings,
            teardownFailed = runtime.owners.teardownFailed,
        )
    }
    val settingsState by settingsVm.state.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableStateOf(HomeMode.Conversation) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var listeningSettingsRequested by remember(mode) { mutableStateOf(false) }
    var advancedSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var languageChanging by remember { mutableStateOf(false) }
    var surfaceVersion by remember { mutableLongStateOf(0L) }
    fun canChangeSurface() = !languageChanging && !runtime.owners.artifactUpdateReserved.value
    var interfaceLanguageError by remember { mutableStateOf(false) }
    fun openSettings(advanced: Boolean) {
        if (!canChangeSurface() || settingsOpen) return
        surfaceVersion++
        interfaceLanguageError = false
        advancedSettingsOpen = advanced
        settingsVm.beginEditing()
        settingsOpen = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { listeningSettingsRequested = false }
    val configuration = LocalConfiguration.current
    val interfaceLanguage = remember(context, configuration) { InterfaceLanguage.current(context) }

    TranslationSetupGate(
        state = settingsState,
        providers = runtime.registry.descriptors,
        onComplete = settingsVm::completeTranslationSetup,
        onRetry = settingsVm::retry,
    ) {
        val saved by runtime.settings.state.collectAsStateWithLifecycle()
        val current = saved.settings ?: settingsState.draft
        val languages = remember(runtime, current.translationEngineId) {
            runtime.registry.languages(current.translationEngineId)
        }
        CompositionLocalProvider(LocalTranslationLanguages provides languages) {
            TranslatorHomeLayout(
                mode = mode,
                onModeChanged = {
                    if (canChangeSurface() && !settingsOpen && mode != it) {
                        surfaceVersion++
                        mode = it
                    }
                },
                onOpenSettings = {
                    if (mode == HomeMode.Listening && canChangeSurface()) listeningSettingsRequested = true
                    else openSettings(advanced = false)
                },
                conversationContent = { homeControls ->
                    ConversationRoute(
                        captureFactory, onLanguageTransitionChanged = { languageChanging = it },
                        homeControls = homeControls,
                        onOpenText = {
                            if (canChangeSurface() && !settingsOpen) {
                                surfaceVersion++
                                mode = HomeMode.Text
                            }
                        },
                        screenAwake = screenAwake,
                        isActiveSurface = { mode == HomeMode.Conversation && !settingsOpen },
                        surfaceVersion = { surfaceVersion },
                        onOpenAdvancedSettings = { openSettings(advanced = true) },
                        delegateDecorators = delegateDecorators,
                    )
                },
                listeningContent = {
                    io.github.ngoroth.offlinetranslator.listening.ListeningRoute(runtime, listeningCaptureFactory, screenAwake,
                        visible = !settingsOpen, isActiveSurface = { mode == HomeMode.Listening && !settingsOpen },
                        onLanguageTransitionChanged = { languageChanging = it },
                        onOpenSettings = { openSettings(advanced = true) },
                        settingsRequested = listeningSettingsRequested,
                        onCancelSettings = { listeningSettingsRequested = false },
                        onSettingsReady = {
                            listeningSettingsRequested = false
                            openSettings(advanced = false)
                        },
                    )
                },
                textContent = { homeControls ->
                    TranslationRoute(homeControls = homeControls, onLanguageTransitionChanged = { languageChanging = it },
                        screenAwake = screenAwake, isActiveSurface = { mode == HomeMode.Text && !settingsOpen },
                        surfaceVersion = { surfaceVersion })
                },
            )
        }
        if (settingsOpen) {
            val preview = runtime.registry.selectTranslator(current, settingsState.draft.translationEngineId)
            SettingsSheet(
                replacesPair = current.languagePair != preview.languagePair || current.listeningLanguagePair != preview.listeningLanguagePair,
                state = settingsState.copy(editable = settingsState.editable && !languageChanging),
                providers = runtime.registry.descriptors,
                onDraftChanged = settingsVm::updateDraft,
                onApply = { if (canChangeSurface()) settingsVm.apply() },
                onReset = { if (canChangeSurface()) settingsVm.reset() },
                onRetry = { settingsVm.retry() },
                onClose = {
                    settingsVm.cancelDraft()
                    settingsOpen = false
                },
                appTheme = appTheme,
                onAppThemeSelected = onAppThemeSelected,
                interfaceLanguage = interfaceLanguage,
                onInterfaceLanguageSelected = { language ->
                    interfaceLanguageError = try {
                        InterfaceLanguage.apply(context, language)
                        false
                    } catch (_: RuntimeException) {
                        true
                    }
                },
                interfaceLanguageError = interfaceLanguageError,
                recognitionModels = { enabled ->
                    io.github.ngoroth.offlinetranslator.settings.RecognitionModels(
                        enabled, runtime::recognitionModels, runtime::restoreRecognitionModel,
                        runtime::removeRecognitionModel,
                    )
                },
                initiallyExpanded = advancedSettingsOpen,
            )
        }
    }
}

