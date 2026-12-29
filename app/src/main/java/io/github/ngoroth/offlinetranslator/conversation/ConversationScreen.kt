package io.github.ngoroth.offlinetranslator.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.ConversationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationPhase
import io.github.ngoroth.offlinetranslator.core.ConversationState
import io.github.ngoroth.offlinetranslator.core.ConversationTranscript
import io.github.ngoroth.offlinetranslator.core.ConversationTranscriptStatus
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.SpeechOutputReadiness
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionReadiness
import io.github.ngoroth.offlinetranslator.ui.CaptureStatus
import io.github.ngoroth.offlinetranslator.ui.LanguagePairControls
import io.github.ngoroth.offlinetranslator.core.TranslationArtifactUpdateState
import io.github.ngoroth.offlinetranslator.core.TranslationProviderDescriptor
import io.github.ngoroth.offlinetranslator.ui.languageName
import io.github.ngoroth.offlinetranslator.ui.configurationProblemMessage
import io.github.ngoroth.offlinetranslator.ui.ProviderAttribution
import io.github.ngoroth.offlinetranslator.ui.TranslatorHelp
import io.github.ngoroth.offlinetranslator.ui.PreparationProgress
import io.github.ngoroth.offlinetranslator.ui.TranslationArtifactUpdateCard
import io.github.ngoroth.offlinetranslator.core.SpeechModelInstallState
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus

object ConversationTestTags {
    const val PREPARE = "conversation_prepare"
    const val SESSION_ACTION = "conversation_session_action"
    const val CONTENT = "conversation_content"
    const val CURRENT_TURN = "conversation_current_turn"
    const val PREVIOUS_TURN = "conversation_previous_turn"
    const val ORIGINAL = "conversation_original"
    const val TRANSLATION = "conversation_translation"
    const val INCOMPLETE = "conversation_incomplete"
    const val EMPTY_STATE = "conversation_empty_state"
    const val PREPARATION = "conversation_preparation"
    const val PREPARATION_PROGRESS = "conversation_preparation_progress"
    const val SESSION_ERROR = "conversation_session_error"
    const val PERMISSION_ERROR = "conversation_permission_error"
    const val LANGUAGE_FIRST = "conversation_language_0"
    const val LANGUAGE_SECOND = "conversation_language_1"
    const val LANGUAGE_CHANGE_ERROR = "conversation_language_change_error"
    const val LANGUAGE_SWAP = "conversation_language_swap"
    const val OPEN_TEXT = "conversation_open_text"
    const val OUTPUT_READINESS = "conversation_output_readiness"
    const val INSTALL_VOICES = "conversation_install_voices"
    const val RECHECK = "conversation_recheck"
    const val INSTALL_ERROR = "conversation_install_error"
    const val RECOGNITION_READINESS = "conversation_recognition_readiness"
    const val RECHECK_RECOGNITION = "conversation_recheck_recognition"
    const val OPEN_ADVANCED_SETTINGS = "conversation_open_advanced_settings"
    const val INSTALL_RECOGNITION_DATA = "conversation_install_recognition_data"
    const val RECOGNITION_INSTALL_ERROR = "conversation_recognition_install_error"
    const val CAPTURE_STATUS = "conversation_capture_status"
    const val CAPTURE_REASON = "conversation_capture_reason"
    const val SPEECH_OUTPUT = "conversation_speech_output"
    const val OUTPUT_SETTINGS = "conversation_output_settings"
    const val SPEECH_OUTPUT_UNAVAILABLE = "conversation_speech_output_unavailable"
    const val SPEECH_OUTPUT_SAVE_ERROR = "conversation_speech_output_save_error"
    const val SPEECH_OUTPUT_CHANGING = "conversation_speech_output_changing"
}



@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ConversationScreen(
    state: ConversationState,
    models: List<SpeechModelStatus>,
    downloadPackages: List<SpeechModelStatus>,
    preparation: ConversationPreparation,
    ready: Boolean,
    permissionDenied: Boolean,
    onPrepare: () -> Unit,
    onSessionAction: () -> Unit,
    provider: TranslationProviderDescriptor? = null,
    configurationProblem: ConfigurationProblem? = null,
    pair: LanguagePair = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
    conversationCoverage: Set<LanguageId> = emptySet(),
    languageSelectionEnabled: Boolean = true,
    languageChanging: Boolean = false,
    languageChangeError: ConversationLanguageChangeError? = null,
    onPairSelected: (LanguagePair) -> Unit = {},
    onOpenText: () -> Unit = {},
    systemOutput: Boolean = false,
    outputReadiness: SpeechOutputReadiness? = null,
    canInstallVoiceData: Boolean = false,
    installError: Boolean = false,
    onInstallVoiceData: () -> Unit = {},
    onRecheck: () -> Unit = {},
    ownerAvailable: Boolean = true,
    systemRecognition: Boolean = false,
    recognitionReadiness: SpeechRecognitionReadiness? = null,
    canChooseLocalRecognition: Boolean = false,
    onOpenAdvancedSettings: () -> Unit = {},
    translationPreparation: io.github.ngoroth.offlinetranslator.core.TranslationPreparationState? = null,
    preparationFailure: io.github.ngoroth.offlinetranslator.core.TranslationFailure? = null,
    canInstallRecognitionData: Boolean = false,
    recognitionInstallError: Boolean = false,
    onInstallRecognitionData: () -> Unit = {},
    speechRecognitionService: String? = null,
    speechOutputEnabled: Boolean = true,
    speechOutputChanging: Boolean = false,
    speechOutputUnavailable: Boolean = false,
    speechOutputProblem: ConfigurationProblem? = null,
    speechOutputSaveError: Boolean = false,
    onToggleSpeechOutput: () -> Unit = {},
    artifactUpdate: TranslationArtifactUpdateState? = null,
    artifactUpdating: Boolean = false,
    artifactUpdateEnabled: Boolean = true,
    onUpdateArtifact: () -> Unit = {},
    homeControls: (@Composable () -> Unit)? = null,
) {
    val activeProvider = if (artifactUpdate == null) provider else artifactUpdate.activeProvider
    val preparing = preparation == ConversationPreparation.CHECKING ||
        preparation == ConversationPreparation.INSTALLING || preparation == ConversationPreparation.TRANSLATION
    val languageBlocked = languageChangeError == ConversationLanguageChangeError.TEARDOWN ||
        languageChangeError == ConversationLanguageChangeError.OPEN
    val controlsBlocked = languageBlocked || artifactUpdating
    val canEditLanguages = languageSelectionEnabled && !languageChanging && !controlsBlocked && !preparing
    val visibleTranslationPreparation = translationPreparation?.phase ==
        io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.FAILED ||
        (ownerAvailable && preparation == ConversationPreparation.TRANSLATION && translationPreparation?.phase in setOf(
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.VERIFYING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.DOWNLOADING,
        ))
    val speechWorkVisible = ownerAvailable && preparation == ConversationPreparation.INSTALLING
    val preparationWorkVisible = speechWorkVisible ||
        (visibleTranslationPreparation && translationPreparation?.phase !=
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.FAILED)
    val confirmedMissing = ownerAvailable && preparation == ConversationPreparation.IDLE && !ready
    val outputRecoveryVisible = speechOutputEnabled || speechOutputUnavailable
    val preparingSpeechOutput = !systemOutput && outputRecoveryVisible && speechOutputProblem == null &&
        outputReadiness != null && outputReadiness != SpeechOutputReadiness.READY
    val preparationRecoveryVisible = confirmedMissing || preparation == ConversationPreparation.ERROR ||
        visibleTranslationPreparation || preparationFailure != null || translationPreparation?.lastFailure != null ||
        preparation == ConversationPreparation.INSTALLING || preparingSpeechOutput ||
        (systemRecognition && recognitionReadiness != null && recognitionReadiness != SpeechRecognitionReadiness.READY)
    val recoveryVisible = preparationRecoveryVisible || artifactUpdate?.offerAvailable == true || artifactUpdating ||
        configurationProblem != null || permissionDenied ||
        languageChangeError != null || (outputRecoveryVisible && installError) || state.failure != null ||
        state.translationFailure != null || state.phase == ConversationPhase.ERROR ||
        speechOutputUnavailable || speechOutputSaveError || speechOutputChanging ||
        (outputRecoveryVisible && (speechOutputProblem != null ||
            (outputReadiness != null && outputReadiness != SpeechOutputReadiness.READY))) || recognitionInstallError
    val captureActive = state.captureActive && state.sessionActive && ownerAvailable &&
        !languageChanging && !languageBlocked
    val draining = state.phase == ConversationPhase.DRAINING
    val captureStatus = when {
        draining -> R.string.conversation_capture_stopped
        captureActive -> R.string.conversation_capture_active
        state.phase == ConversationPhase.ERROR || permissionDenied || languageBlocked ->
            R.string.conversation_capture_stopped
        state.sessionActive || preparationWorkVisible || languageChanging -> R.string.conversation_capture_wait
        state.failure != null -> R.string.conversation_capture_stopped
        else -> R.string.conversation_capture_off
    }
    val captureReason = when {
        draining -> R.string.conversation_draining
        captureStatus != R.string.conversation_capture_wait -> null
        languageChanging -> R.string.conversation_languages_changing
        state.sessionActive && state.phase == ConversationPhase.SPEAKING -> R.string.conversation_speaking
        state.sessionActive && state.phase == ConversationPhase.PREPARING -> R.string.conversation_phase_preparing
        state.sessionActive && state.phase == ConversationPhase.UNDERSTANDING -> R.string.conversation_understanding
        state.sessionActive && state.phase == ConversationPhase.TRANSLATING -> R.string.conversation_translating
        preparationWorkVisible -> if (preparation == ConversationPreparation.INSTALLING)
            preparationLabel(preparation) else when (translationPreparation?.phase) {
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.VERIFYING -> R.string.translation_verifying
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING -> R.string.translation_loading
                else -> R.string.status_downloading
            }
        else -> R.string.conversation_capture_paused
    }
    val darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val (backdrop, footer) = when (captureStatus) {
        R.string.conversation_capture_active -> if (darkSurface) Color(0xFF152419) to Color(0xFF243B2A)
            else Color(0xFFF1F6EE) to Color(0xFFDCE9D6)
        R.string.conversation_capture_wait -> if (darkSurface) Color(0xFF282114) to Color(0xFF413419)
            else Color(0xFFFAF5EA) to Color(0xFFF1E3C6)
        else -> MaterialTheme.colorScheme.surface.let { it to it }
    }

    val outputState = stringResource(if (speechOutputEnabled) R.string.conversation_output_on else R.string.conversation_output_off)
    val outputAction = stringResource(if (speechOutputEnabled) R.string.conversation_output_disable else R.string.conversation_output_enable)
    val sessionActionDescription = stringResource(if (state.sessionActive) R.string.conversation_stop else R.string.conversation_start)
    val current = state.transcripts.lastOrNull()
    val scroll = rememberScrollState()
    // A terminal error can end capture without adding a turn below the previous one.
    LaunchedEffect(current?.id, draining, state.phase == ConversationPhase.ERROR) { scroll.scrollTo(0) }

    val compactHeightThreshold = 480.dp
    val insetPadding = if (homeControls != null) Modifier.statusBarsPadding() else Modifier
    BoxWithConstraints(Modifier.fillMaxSize().background(backdrop).then(insetPadding)) {
        // Share the scroll viewport with Home controls rather than squeezing the body to zero.
        val scrollHomeControls = maxHeight < compactHeightThreshold
        Column(Modifier.fillMaxSize()) {
            if (!scrollHomeControls && homeControls != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { homeControls() }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // On short screens only the short status is pinned; the reason can scroll with the content.
                val compactHeight = maxHeight < compactHeightThreshold
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val emptyHeight = (maxHeight - 180.dp).coerceIn(0.dp, 320.dp)
            val fieldHeight = minOf(320.dp, maxHeight * 0.85f)
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(scroll).testTag(ConversationTestTags.CONTENT),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
            if (scrollHomeControls) homeControls?.invoke()
            Column(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (compactHeight && captureReason != null) ConversationCaptureReason(captureReason)
                LanguagePairControls(
                    pair = pair, enabled = canEditLanguages,
                    firstLabel = stringResource(R.string.language_participant_first),
                    secondLabel = stringResource(R.string.language_participant_second),
                    firstTag = ConversationTestTags.LANGUAGE_FIRST, secondTag = ConversationTestTags.LANGUAGE_SECOND,
                    swapTag = ConversationTestTags.LANGUAGE_SWAP, onPairSelected = onPairSelected,
                    conversationCoverage = conversationCoverage,
                )
                TranslatorHelp(conversation = true, provider = provider, activeProvider = activeProvider)
                if (languageChanging) {
                    Text(stringResource(R.string.conversation_languages_changing))
                }
                languageChangeError?.let {
                    Text(
                        stringResource(when (it) {
                            ConversationLanguageChangeError.SAVE -> R.string.conversation_language_save_error
                            ConversationLanguageChangeError.OPEN -> R.string.conversation_open_error
                            ConversationLanguageChangeError.TEARDOWN -> R.string.conversation_language_teardown_error
                        }),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(ConversationTestTags.LANGUAGE_CHANGE_ERROR),
                    )
                }
                if (systemRecognition && recognitionReadiness != null && recognitionReadiness != SpeechRecognitionReadiness.READY) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recognitionReadiness?.let {
                            Text(stringResource(recognitionReadinessLabel(it, speechRecognitionService != null)),
                                modifier = Modifier.testTag(ConversationTestTags.RECOGNITION_READINESS))
                        }
                        if (canInstallRecognitionData) {
                            Text(stringResource(R.string.conversation_recognition_install_hint))
                            TextButton(onInstallRecognitionData,
                                enabled = ownerAvailable && !preparing && !languageChanging && !controlsBlocked && !state.sessionActive,
                                modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.INSTALL_RECOGNITION_DATA)) {
                                Text(stringResource(R.string.conversation_install_recognition_data))
                            }
                        }
                        if (recognitionInstallError) Text(stringResource(R.string.conversation_recognition_install_error),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag(ConversationTestTags.RECOGNITION_INSTALL_ERROR))
                        TextButton(onRecheck,
                            enabled = ownerAvailable && !preparing && !languageChanging && !controlsBlocked && !state.sessionActive,
                            modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.RECHECK_RECOGNITION)) {
                            Text(stringResource(R.string.conversation_recheck_recognition))
                        }
                        if (canChooseLocalRecognition || recognitionReadiness == SpeechRecognitionReadiness.INCOMPATIBLE_SERVICE ||
                            recognitionReadiness == SpeechRecognitionReadiness.ENGINE_UNAVAILABLE) {
                            TextButton(onOpenAdvancedSettings,
                                enabled = !preparing && !languageChanging && !controlsBlocked && !state.sessionActive,
                                modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.OPEN_ADVANCED_SETTINGS)) {
                                Text(stringResource(R.string.conversation_recognition_settings_action))
                            }
                        }
                    }
                }
                if (permissionDenied) {
                    Text(stringResource(R.string.conversation_permission_denied), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(ConversationTestTags.PERMISSION_ERROR))
                }
                if (speechOutputChanging) {
                    Text(stringResource(R.string.conversation_output_changing),
                        modifier = Modifier.testTag(ConversationTestTags.SPEECH_OUTPUT_CHANGING))
                }
                if (speechOutputSaveError) {
                    Text(stringResource(R.string.conversation_output_save_error),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(ConversationTestTags.SPEECH_OUTPUT_SAVE_ERROR))
                }
                if (configurationProblem != null || (outputRecoveryVisible && (installError ||
                    speechOutputUnavailable || speechOutputProblem != null ||
                    (outputReadiness != null && outputReadiness != SpeechOutputReadiness.READY)))) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (speechOutputUnavailable) {
                            Text(stringResource(R.string.conversation_output_unavailable),
                                modifier = Modifier.testTag(ConversationTestTags.SPEECH_OUTPUT_UNAVAILABLE),
                                textAlign = TextAlign.Center)
                        }
                        if (configurationProblem != null) {
                            Text(
                                if (pair.source !in conversationCoverage || pair.target !in conversationCoverage)
                                    stringResource(R.string.conversation_pair_unavailable)
                                else configurationProblemMessage(configurationProblem),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                            TextButton(onOpenText, enabled = !artifactUpdating,
                                modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.OPEN_TEXT)) {
                                Text(stringResource(R.string.conversation_open_text))
                            }
                        }
                        if (outputRecoveryVisible && speechOutputProblem != null) {
                            Text(configurationProblemMessage(speechOutputProblem), textAlign = TextAlign.Center)
                            TextButton(onOpenAdvancedSettings,
                                enabled = !preparing && !languageChanging && !controlsBlocked && !state.sessionActive,
                                modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.OUTPUT_SETTINGS)) {
                                Text(stringResource(R.string.conversation_recognition_settings_action))
                            }
                        }
                        if (outputRecoveryVisible && outputReadiness != null && outputReadiness != SpeechOutputReadiness.READY) {
                            Text(stringResource(if (systemOutput) when (outputReadiness) {
                                SpeechOutputReadiness.MISSING_LOCAL_VOICE -> R.string.system_voice_missing
                                SpeechOutputReadiness.ENGINE_UNAVAILABLE -> R.string.system_engine_unavailable
                                SpeechOutputReadiness.INITIALIZATION_FAILED -> R.string.system_engine_initialization_failed
                                SpeechOutputReadiness.READY -> R.string.conversation_resource_ready
                            } else when (outputReadiness) {
                                SpeechOutputReadiness.MISSING_LOCAL_VOICE -> R.string.conversation_failure_models
                                else -> R.string.conversation_failure_preparation
                            }), modifier = Modifier.testTag(ConversationTestTags.OUTPUT_READINESS), textAlign = TextAlign.Center)
                            if (systemOutput) {
                                if (canInstallVoiceData) TextButton(onInstallVoiceData,
                                    enabled = ownerAvailable && !preparing && !languageChanging && !controlsBlocked && !state.sessionActive,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.INSTALL_VOICES)) {
                                    Text(stringResource(R.string.system_install_voices))
                                }
                                TextButton(onRecheck, enabled = ownerAvailable && !preparing && !languageChanging && !languageBlocked && !state.sessionActive,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag(ConversationTestTags.RECHECK)) {
                                    Text(stringResource(R.string.system_recheck))
                                }
                            }
                        }
                        if (speechOutputUnavailable && !speechOutputEnabled && state.sessionActive) {
                            Text(stringResource(R.string.conversation_output_recovery_after_stop), textAlign = TextAlign.Center)
                        }
                        if (outputRecoveryVisible && installError) Text(stringResource(R.string.system_voice_install_error),
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(ConversationTestTags.INSTALL_ERROR))
                    }
                }
                state.failure?.let { failure ->
                    Text(stringResource(state.translationFailure?.let { typed ->
                        io.github.ngoroth.offlinetranslator.ui.translationFailureLabel(typed)
                    } ?: failureLabel(failure)), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(ConversationTestTags.SESSION_ERROR))
                }
                if (configurationProblem == null && preparationRecoveryVisible) {
                    Card(Modifier.fillMaxWidth().testTag(ConversationTestTags.PREPARATION)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (preparationFailure == null && (preparation == ConversationPreparation.ERROR || confirmedMissing)) {
                                Text(stringResource(preparationLabel(preparation)), style = MaterialTheme.typography.bodyMedium,
                                    color = if (preparation == ConversationPreparation.ERROR) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurface)
                            }
                            if (confirmedMissing) Text(stringResource(R.string.model_prepare_hint))
                            if (translationPreparation != null && visibleTranslationPreparation) {
                                io.github.ngoroth.offlinetranslator.ui.TranslationPreparation(translationPreparation)
                            } else translationPreparation?.lastFailure?.let {
                                Text(stringResource(io.github.ngoroth.offlinetranslator.ui.translationFailureLabel(it)), color = MaterialTheme.colorScheme.error)
                            }
                            preparationFailure?.let {
                                val message = if (it is io.github.ngoroth.offlinetranslator.core.PreparationFailure.Recognition) {
                                    stringResource(R.string.speech_package_error, io.github.ngoroth.offlinetranslator.ui.languageName(it.language))
                                } else stringResource(io.github.ngoroth.offlinetranslator.ui.translationFailureLabel(it))
                                Text(message, color = MaterialTheme.colorScheme.error)
                            }
                            if (speechWorkVisible) {
                                val systemDownload = systemRecognition &&
                                    recognitionReadiness == SpeechRecognitionReadiness.DOWNLOADING
                                val verifying = !systemDownload &&
                                    downloadPackages.any { it.state == SpeechModelInstallState.VERIFYING }
                                val downloading = systemDownload ||
                                    downloadPackages.any { it.state == SpeechModelInstallState.DOWNLOADING }
                                var total = 0.0
                                var downloaded = 0.0
                                var known = downloadPackages.isNotEmpty() && !systemDownload
                                downloadPackages.forEach { resource ->
                                    known = known && resource.sizeBytes > 0 &&
                                        (resource.state != SpeechModelInstallState.DOWNLOADING || resource.downloadedBytes >= 0)
                                    total += resource.sizeBytes.toDouble()
                                    downloaded += when (resource.state) {
                                        SpeechModelInstallState.READY -> resource.sizeBytes.toDouble()
                                        SpeechModelInstallState.DOWNLOADING ->
                                            resource.downloadedBytes.coerceIn(0, resource.sizeBytes.coerceAtLeast(0)).toDouble()
                                        else -> 0.0
                                    }
                                }
                                PreparationProgress(
                                    label = stringResource(when {
                                        verifying -> R.string.speech_verifying
                                        downloading -> R.string.speech_downloading
                                        else -> R.string.conversation_preparing_languages
                                    }),
                                    downloadedBytes = if (downloading && !verifying && known) downloaded else null,
                                    totalBytes = if (downloading && !verifying && known) total else null,
                                    modifier = Modifier.testTag(ConversationTestTags.PREPARATION_PROGRESS),
                                )
                            }
                            Button(
                                onClick = onPrepare,
                                enabled = ownerAvailable && !preparing && !speechOutputChanging && !state.sessionActive &&
                                    recognitionReadiness != SpeechRecognitionReadiness.UNSUPPORTED &&
                                    recognitionReadiness != SpeechRecognitionReadiness.INCOMPATIBLE_SERVICE &&
                                    recognitionReadiness != SpeechRecognitionReadiness.ENGINE_UNAVAILABLE &&
                                    !languageChanging && !controlsBlocked,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(ConversationTestTags.PREPARE),
                            ) { Text(stringResource(R.string.conversation_prepare)) }
                        }
                    }
                }
                if (!state.sessionActive) {
                    TranslationArtifactUpdateCard(artifactUpdate,
                        artifactUpdateEnabled && ownerAvailable && !preparing && !speechOutputChanging &&
                            !languageChanging && !controlsBlocked && configurationProblem == null,
                        onUpdateArtifact)
                }
                if (current != null) {
                    val last = state.transcripts.lastIndex
                    for (index in last downTo maxOf(0, last - 1)) {
                        val row = state.transcripts[index]
                        key(row.id) { TranscriptCard(row, primary = index == last, fieldHeight = fieldHeight) }
                    }
                } else {

                    Column(
                        Modifier.fillMaxWidth().heightIn(min = if (recoveryVisible) 0.dp else emptyHeight)
                            .testTag(ConversationTestTags.EMPTY_STATE).padding(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Image(painterResource(R.drawable.conversation_empty), contentDescription = null,
                            modifier = Modifier.size(96.dp),
                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant))
                        Text(stringResource(R.string.conversation_empty_title),
                            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(stringResource(R.string.conversation_empty), textAlign = TextAlign.Center)
                        Text(stringResource(R.string.conversation_empty_result),
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        }
        Surface(color = footer, tonalElevation = if (footer == backdrop) 3.dp else 0.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = if (compactHeight) 4.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ConversationCaptureStatus(captureStatus, captureReason.takeUnless { compactHeight }, compactHeight)
                    Row(Modifier.widthIn(max = 372.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TooltipBox(
                            positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                            tooltip = { PlainTooltip { Text("$outputState\n$outputAction") } },
                            state = rememberTooltipState(),
                        ) {
                            IconToggleButton(
                                checked = speechOutputEnabled,
                                onCheckedChange = { onToggleSpeechOutput() },
                                enabled = ((!speechOutputChanging && !preparing) || speechOutputEnabled) && !languageChanging && !controlsBlocked &&
                                    (ownerAvailable || !state.sessionActive),
                                modifier = Modifier.size(56.dp)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                    .testTag(ConversationTestTags.SPEECH_OUTPUT).semantics {
                                    contentDescription = outputAction
                                    stateDescription = outputState
                                    onClick(label = outputAction, action = null)
                                },
                            ) {
                                Icon(painterResource(if (speechOutputEnabled) R.drawable.conversation_speaker else R.drawable.conversation_speaker_off),
                                    contentDescription = null, modifier = Modifier.size(28.dp))
                            }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Button(
                                onClick = onSessionAction,
                                contentPadding = if (compactHeight) PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                                    else androidx.compose.material3.ButtonDefaults.ContentPadding,
                                enabled = state.sessionActive || (ownerAvailable && configurationProblem == null && ready && !preparing &&
                                    (!systemRecognition || recognitionReadiness == SpeechRecognitionReadiness.READY) &&
                                    !languageChanging && !controlsBlocked),
                                modifier = Modifier.widthIn(max = 244.dp).fillMaxWidth().heightIn(min = 56.dp)
                                    .testTag(ConversationTestTags.SESSION_ACTION).semantics {
                                        contentDescription = sessionActionDescription
                                        onClick(label = sessionActionDescription, action = null)
                                    },
                            ) {
                                Text(stringResource(if (state.sessionActive) R.string.conversation_stop_short else R.string.conversation_start_short),
                                    textAlign = TextAlign.Center)
                            }
                        }
                        // Equal side slots keep the primary action on the screen axis.
                        Spacer(Modifier.width(56.dp))
                    }
                    CompositionLocalProvider(
                        LocalTextStyle provides MaterialTheme.typography.bodySmall,
                        LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        ProviderAttribution(activeProvider)
                    }
                }
            }
        }
    }
            }
        }
    }
}

@Composable
private fun ConversationCaptureStatus(captureStatus: Int, captureReason: Int?, compact: Boolean) {
    val captureActive = captureStatus == R.string.conversation_capture_active
    Column(
        Modifier.fillMaxWidth().testTag(ConversationTestTags.CAPTURE_STATUS)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CaptureStatus(captureActive, captureStatus,
            textStyle = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleLarge)
        if (captureReason != null) ConversationCaptureReason(captureReason)
    }
}

@Composable
private fun ConversationCaptureReason(reason: Int) {
    Text(
        stringResource(reason),
        modifier = Modifier.fillMaxWidth().testTag(ConversationTestTags.CAPTURE_REASON),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}



@Composable
private fun TranscriptCard(row: ConversationTranscript, primary: Boolean, fieldHeight: Dp) {
    val translation = row.translation
    val incomplete = row.status == ConversationTranscriptStatus.INCOMPLETE
    Card(
        modifier = Modifier.fillMaxWidth().testTag(
            if (primary) ConversationTestTags.CURRENT_TURN else ConversationTestTags.PREVIOUS_TURN,
        ),
        colors = CardDefaults.cardColors(containerColor =
            if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(if (primary) R.string.conversation_current_turn else R.string.conversation_previous_turn),
                style = MaterialTheme.typography.labelLarge,
            )
            if (incomplete) {
                Text(stringResource(transcriptLabel(row.status)), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(ConversationTestTags.INCOMPLETE)
                        .semantics { liveRegion = LiveRegionMode.Polite })
            }
            row.direction?.let {
                Text("${languageName(it.source)} → ${languageName(it.target)}",
                    style = MaterialTheme.typography.labelMedium)
            }
            if (row.original.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.conversation_original), style = MaterialTheme.typography.labelMedium)
                    TranscriptField(row.original, ConversationTestTags.ORIGINAL, fieldHeight,
                        if (primary) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium)
                }
            }
            if (!incomplete) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.conversation_translation), style = MaterialTheme.typography.labelMedium)
                    val style = if (primary) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium
                    if (translation == null) {
                        Text(stringResource(transcriptLabel(row.status)), style = style)
                    } else {
                        TranscriptField(translation, ConversationTestTags.TRANSLATION, fieldHeight, style)
                    }
                }
            }
            if (translation != null) {
                Text(stringResource(transcriptLabel(row.status)), style = MaterialTheme.typography.bodySmall)
            }
            row.failure?.let { Text(stringResource(row.translationFailure?.let { typed ->
                io.github.ngoroth.offlinetranslator.ui.translationFailureLabel(typed)
            } ?: failureLabel(it)), color = MaterialTheme.colorScheme.error) }
        }
    }
}


@Composable
private fun TranscriptField(text: String, tag: String, fieldHeight: Dp, style: TextStyle) {
    val ends = remember(text) { transcriptBlockEnds(text) }
    if (ends.isEmpty()) {
        SelectionContainer { Text(text, modifier = Modifier.testTag(tag), style = style) }
        return
    }

    // The enclosing row key follows a turn from current to previous. Keep only offsets in memory.
    val scroll = remember(tag) { LazyListState() }
    LazyColumn(
        state = scroll,
        modifier = Modifier.fillMaxWidth().heightIn(max = fieldHeight).testTag(tag)
            .semantics { collectionInfo = CollectionInfo(ends.size, 1) },
    ) {
        items(ends.size) { index ->
            val start = if (index == 0) 0 else ends[index - 1]
            val block = remember(text, index) { text.substring(start, ends[index]) }
            // A selection must not depend on off-screen lazy items remaining composed.
            SelectionContainer {
                Text(block, style = style, modifier = Modifier.semantics {
                    collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
                })
            }
        }
    }
}

private const val BLOCK_UNITS = 512
private const val BLOCK_LINES = 32

/** Exclusive UTF-16 ends. An empty index means the whole field fits in one Text. */
private fun transcriptBlockEnds(text: String): List<Int> {
    var start = 0
    var ends: MutableList<Int>? = null
    while (start < text.length) {
        val limit = minOf(start + BLOCK_UNITS, text.length)
        var end = start
        var lines = 1
        var wordEnd = start
        while (end < limit) {
            val char = text[end]
            if (char == '\n' || char == '\r' || char == '\u0085' || char == '\u2028' || char == '\u2029') {
                if (lines == BLOCK_LINES) break
                lines++
                if (char == '\r' && text.getOrNull(end + 1) == '\n') {
                    if (end + 1 == limit) break
                    end++
                }
            }
            end++
            if (char.isWhitespace()) wordEnd = end
        }
        if (end == text.length && ends == null) return emptyList()
        if (end == limit && end < text.length) {
            if (wordEnd - start >= BLOCK_UNITS / 2) end = wordEnd
            else if (text[end - 1].isHighSurrogate()) end--
        }
        if (ends == null) ends = ArrayList(text.length / BLOCK_UNITS + 1)
        ends.add(end)
        start = end
    }
    return ends.orEmpty()
}

private fun preparationLabel(value: ConversationPreparation) = when (value) {
    ConversationPreparation.CHECKING -> R.string.conversation_checking
    ConversationPreparation.INSTALLING -> R.string.conversation_preparing_languages
    ConversationPreparation.TRANSLATION -> R.string.conversation_preparing_translation
    ConversationPreparation.IDLE -> R.string.conversation_preparation_missing
    ConversationPreparation.ERROR -> R.string.conversation_preparation_error
}



private fun transcriptLabel(value: ConversationTranscriptStatus) = when (value) {
    ConversationTranscriptStatus.UNDERSTANDING -> R.string.conversation_understanding
    ConversationTranscriptStatus.TRANSLATING -> R.string.conversation_translating
    ConversationTranscriptStatus.SPEAKING -> R.string.conversation_speaking
    ConversationTranscriptStatus.COMPLETE -> R.string.conversation_complete
    ConversationTranscriptStatus.ERROR -> R.string.conversation_turn_error
    ConversationTranscriptStatus.INTERRUPTED -> R.string.conversation_interrupted
    ConversationTranscriptStatus.INCOMPLETE -> R.string.conversation_incomplete
}

private fun failureLabel(value: ConversationFailure) = when (value) {
    ConversationFailure.MODELS_MISSING -> R.string.conversation_failure_models
    ConversationFailure.PREPARATION_FAILED -> R.string.conversation_failure_preparation
    ConversationFailure.PERMISSION_DENIED -> R.string.conversation_permission_denied
    ConversationFailure.MICROPHONE_UNAVAILABLE -> R.string.conversation_failure_microphone
    ConversationFailure.CAPTURE_FAILED -> R.string.conversation_failure_capture
    ConversationFailure.SPEECH_TOO_LONG -> R.string.conversation_failure_speech_too_long
    ConversationFailure.UNSUPPORTED_LANGUAGE -> R.string.conversation_failure_language
    ConversationFailure.UNDETERMINED_LANGUAGE -> R.string.conversation_failure_undetermined_language
    ConversationFailure.RECOGNITION_FAILED -> R.string.conversation_failure_recognition
    ConversationFailure.TRANSLATION_FAILED -> R.string.conversation_failure_translation
    ConversationFailure.PLAYBACK_FAILED -> R.string.conversation_failure_playback
}

internal fun recognitionReadinessLabel(readiness: SpeechRecognitionReadiness, explicitService: Boolean): Int = when (readiness) {
    SpeechRecognitionReadiness.READY -> R.string.conversation_recognition_ready
    SpeechRecognitionReadiness.MISSING_LOCAL_MODEL -> R.string.conversation_recognition_missing_model
    SpeechRecognitionReadiness.UNSUPPORTED -> R.string.conversation_recognition_unsupported
    SpeechRecognitionReadiness.INCOMPATIBLE_SERVICE -> R.string.conversation_recognition_incompatible_service
    SpeechRecognitionReadiness.ENGINE_UNAVAILABLE -> if (explicitService) R.string.conversation_recognition_service_unavailable
        else R.string.conversation_recognition_engine_unavailable
    SpeechRecognitionReadiness.SCHEDULED -> R.string.conversation_recognition_scheduled
    SpeechRecognitionReadiness.DOWNLOADING -> R.string.conversation_recognition_downloading
    SpeechRecognitionReadiness.DOWNLOAD_FAILED -> R.string.conversation_recognition_download_failed
    SpeechRecognitionReadiness.CHECK_FAILED -> R.string.conversation_recognition_check_failed
}
