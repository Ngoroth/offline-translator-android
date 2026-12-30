package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import android.content.Context
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.settings.AppSettingsRepository
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.speech.AndroidSpeechLocales
import io.github.ngoroth.offlinetranslator.speech.SystemConversationSpeechOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.coroutines.coroutineContext

/** Process metadata/settings/installers and one retained translator; speech stays route-owned. */
class AppRuntime private constructor(context: Context) {
    private val context = context.applicationContext
    private val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.Main.immediate)
    val settings = AppSettingsRepository(File(this.context.noBackupFilesDir, "settings/app-settings.json"))
    val speechModels = SpeechModelStore(this.context, SherpaSpeechModelCatalog.fromAssets(this.context))
    private val recognitionLifetime = TinyAsr.ModelLifetime(speechModels)
    val catalog: SpeechModelCatalog get() = speechModels.catalog
    private val tencentArtifacts = io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation(this.context)
    private val mozillaPreparation = io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationPreparation(this.context)
    val registry = TranslationEngineRegistry(tencentArtifacts, mozillaPreparation)
    private val translationLifetime = TranslationEngineLifetime(scope, registry)
    internal val owners = RuntimeOwnerController(scope)

    // Android can start the next window before stopping the previous one. Only the
    // last stop backgrounds the shared translator. Capture remains route-owned.
    private var startedActivities = 0

    @androidx.annotation.MainThread
    internal fun activityStarted() {
        if (++startedActivities == 1) enterForeground()
    }

    @androidx.annotation.MainThread
    internal fun activityStopped() {
        if (--startedActivities == 0) leaveForeground()
    }

    fun enterForeground() {
        recognitionLifetime.enterForeground()
        translationLifetime.enterForeground()
    }
    fun leaveForeground() {
        recognitionLifetime.close()
        translationLifetime.leaveForeground()
    }
    fun trimMemory() {
        recognitionLifetime.trim()
        translationLifetime.trimMemory()
    }
    internal val conversationCaptureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine =
        { store, selected -> SherpaSpeechCaptureEngine(this.context, store, selected.vadModelId, selected.vadMinSilenceMs) }
    internal val listeningCaptureFactory = ListeningCaptureRequest.Segmented { store, selected ->
        SherpaSpeechCaptureEngine(this.context, store, selected.vadModelId, selected.vadMinSilenceMs, listening = true)
    }

    val busy = owners.busy
    val editable: StateFlow<Boolean> = busy.map { !it }.stateIn(scope, SharingStarted.Eagerly, true)
    private val validator = SettingsValidator(catalog, registry.descriptors.map { it.id }.toSet(), registry::capability)
    @Volatile private var closed = false
    private val closeLock = Mutex()
    private var closeResult: Result<Unit>? = null

    fun validationProblems(value: AppSettings): List<ConfigurationProblem> = validator.problems(value)
    fun textProblems(value: AppSettings): List<ConfigurationProblem> = validator.textProblems(value)
    fun conversationProblems(value: AppSettings): List<ConfigurationProblem> = validator.conversationProblems(value)
    fun conversationLanguageCoverage(value: AppSettings): Set<LanguageId> = validator.conversationLanguageCoverage(value)

    internal suspend fun removeRecognitionModel(id: String): Boolean =
        owners.saveIfIdle(retainOwner = { it is TextRuntimeOwner }) {
            recognitionLifetime.trim()
            withContext(NonCancellable) { TinyAsr.removeModel(context, speechModels, id) }
        }

    /** Advanced settings never carry a stale main-screen pair across the shared ownership gate. */
    suspend fun applySettings(value: AppSettings): Boolean = applySettings(value, resetSpeechOutput = false)

    suspend fun resetSettings(value: AppSettings): Boolean = applySettings(value, resetSpeechOutput = true)

    private suspend fun applySettings(value: AppSettings, resetSpeechOutput: Boolean): Boolean {
        check(!closed)
        var changed: AppSettings? = null
        suspend fun latestPatch(): AppSettings {
            changed?.let { return it }
            val latest = settings.current()
            return latest.copy(
                speechOutputBackend = value.speechOutputBackend,
                speechOutputEnabled = if (resetSpeechOutput) true else latest.speechOutputEnabled,
                translationEngineId = value.translationEngineId,
                vadModelId = value.vadModelId,
                vadMinSilenceMs = value.vadMinSilenceMs,
                ttsSpeedPercent = value.ttsSpeedPercent,
            ).also { requireValid(it); changed = it }
        }
        return owners.saveIfIdle(
            retainOwner = { owner ->
                val patched = latestPatch()
                when (owner) {
                    is TextRuntimeOwner -> owner.config == patched.textConfig()
                    is ConversationRuntimeOwner -> matches(patched, owner.config) &&
                        owner.pipeline.speechOutputEnabled.value == patched.speechOutputEnabled
                    else -> false
                }
            },
        ) {
            val selected = latestPatch()
            translationLifetime.invalidateSelection(selected.translationEngineId, selected.languagePair)
            settings.save(selected)
        }
    }
    /** Latest-value patch only: never replace an owner or relax the general settings gate. */
    suspend fun saveSpeechOutput(
        owner: ConversationRuntimeOwner?,
        enabled: Boolean,
        isFresh: () -> Boolean,
    ): Boolean {
        check(!closed)
        if (owner == null && enabled) return false
        return owners.saveSpeechOutput(owner, { !closed && isFresh() }) {
            val latest = settings.current()
            if (!isFresh() || (owner != null && !matches(latest, owner.config))) return@saveSpeechOutput false
            coroutineContext.ensureActive()
            if (enabled) {
                val currentOwner = requireNotNull(owner)
                speechOutputProblem(currentOwner.config)?.let { throw InvalidConfigurationException(it) }
                val readiness = currentOwner.pipeline.checkSpeechOutputForEnable() ?: return@saveSpeechOutput false
                if (readiness != SpeechOutputReadiness.READY) throw SpeechOutputUnavailableException(readiness)
                if (!isFresh()) return@saveSpeechOutput false
            }
            settings.updateSpeechOutput(enabled, isFresh)
        }
    }

    fun speechOutputProblem(config: ConversationSessionConfig): ConfigurationProblem? {
        val current = settings.state.value.settings ?: return null
        if (!matches(current, config)) return null
        return validator.speechOutputProblem(current)
    }

    /** First selection never constructs or displaces a route owner, or prepares resources. */
    suspend fun completeTranslationSetup(engineId: String): Boolean {
        check(!closed)
        return owners.saveIfUnowned {
            val latest = settings.current()
            if (latest.translationSetupComplete) return@saveIfUnowned false
            val selected = latest.copy(translationEngineId = engineId, translationSetupComplete = true)
            requireValid(selected)
            coroutineContext.ensureActive()
            settings.save(selected)
            true
        }
    }

    internal fun loadedSettings(): AppSettings? =
        settings.state.value.takeUnless { closed || it.loading || it.loadError }?.settings

    internal fun isFresh(active: () -> Boolean, matches: (AppSettings) -> Boolean): Boolean =
        active() && !owners.teardownFailed.value && loadedSettings()?.let(matches) == true

    internal fun canSelectPair(current: LanguagePair, selected: LanguagePair): Boolean =
        current != selected && !owners.artifactUpdateReserved.value && !owners.teardownFailed.value &&
            LanguageCatalog.find(selected.source) != null && LanguageCatalog.find(selected.target) != null

    /** The route releases its owner first; this commit cannot steal a subsequent contender. */
    suspend fun updateLanguagePair(
        expectedPair: LanguagePair, selectedPair: LanguagePair, isFresh: () -> Boolean = { true },
    ): Boolean {
        check(!closed)
        return owners.saveIfUnowned {
            settings.updateLanguagePair(expectedPair, selectedPair, { !closed && isFresh() }) { changed ->
                requireValid(changed)
                coroutineContext.ensureActive()
                translationLifetime.invalidateSelection(changed.translationEngineId, changed.languagePair)
            }
        }
    }

    internal suspend fun updateListeningLanguagePair(expected: LanguagePair?, selected: LanguagePair?, isFresh: () -> Boolean): Boolean =
        owners.saveIfUnowned {
            check(!closed)
            require(selected == null || LanguageCatalog.find(selected.source) != null && LanguageCatalog.find(selected.target) != null)
            settings.updateListeningLanguagePair(expected, selected, isFresh)
        }

    suspend fun createTextOwner(config: TextRuntimeConfig): TextRuntimeOwner =
        openTextOwner(config, owners.ownershipVersion.value) { true }
            ?: throw CancellationException("Stale text configuration")

    internal suspend fun openTextOwner(
        config: TextRuntimeConfig, initialVersion: Long?, active: () -> Boolean,
    ): TextRuntimeOwner? = owners.open(initialVersion, { isFresh(active) { it.textConfig() == config } }) {
        requireTextValid(checkNotNull(loadedSettings()))
        TextRuntimeOwner(config, translationLifetime.lease(config.engineId, setOf(config.pair)))
    }

    internal fun listeningProblem(settings: AppSettings, request: ListeningCaptureRequest): ConfigurationProblem? =
        validator.listeningProblems(settings, rolling = request is ListeningCaptureRequest.Rolling).firstOrNull()

    internal suspend fun createListeningOwner(
        expected: AppSettings,
        request: ListeningCaptureRequest,
        isFresh: () -> Boolean,
        observeTranslation: ((ListeningTranslationLease) -> ListeningTranslationLease)? = null,
        observeRecognition: ((ConversationRecognitionEngine) -> ConversationRecognitionEngine)? = null,
    ): ListeningRuntimeOwner? {
        val selected = ListeningSelection(expected, request) { id ->
            registry.descriptors.any { it.id == id } && registry.supportsOverlappedListening(id)
        }
        if (validator.listeningProblems(expected, selected.recognition, selected.rolling).isNotEmpty()) return null
        return owners.createIfUnowned(isFresh = { !closed && isFresh() && loadedSettings() == expected }) {
            val scope = CoroutineScope(SupervisorJob(job) + Dispatchers.Main.immediate)
            var models: ConversationModelRepository? = null
            var translation: ListeningTranslationLease? = null
            var capture: SpeechCaptureEngine? = null
            var recognition: ConversationRecognitionEngine? = null
            try {
                capture = request.create(speechModels, selected)
                val lease = translationLifetime.listeningLease(selected.engineId, selected.pair, selected.overlap)
                translation = lease
                val observedLease = observeTranslation?.invoke(lease) ?: lease
                translation = observedLease
                models = SelectedSpeechResources.forListening(speechModels, selected.pair, selected.vadModelId,
                    if (selected.rolling) selected.modelId else if (selected.recognition == RecognitionSelection.TINY_ASR)
                        TinyAsr.modelIds(catalog, listOf(selected.pair.source)).singleOrNull() else null, selected.rolling)
                if (!selected.rolling) {
                    val engine = selected.recognition.createEngine(context, speechModels, selected.pair,
                        selected.speechRecognitionService, listening = true, lifetime = recognitionLifetime)
                    recognition = engine
                    recognition = observeRecognition?.invoke(engine) ?: engine
                }
                ListeningRuntimeOwner(selected.pair, capture, recognition, models, observedLease, scope,
                    streaming = selected.rolling, streamObserver = selected.observer,
                    initialPreview = selected.preview, overlapListeningStages = selected.overlap,
                    systemRecognition = selected.recognition == RecognitionSelection.SYSTEM_OFFLINE)
            } catch (failure: Throwable) {
                withContext(NonCancellable) {
                    suspend fun release(action: suspend () -> Unit) {
                        try { action() } catch (closing: Throwable) { appendReleaseFailure(failure, closing) }
                    }
                    release { capture?.closeAndJoin() }; release { recognition?.closeAndJoin() }
                    release { translation?.closeAndJoin() }; release { models?.close() }
                    release { scope.coroutineContext[Job]?.cancelAndJoin() }
                }
                throw failure
            }
        }
    }

    internal suspend fun createConversationOwner(
        config: ConversationSessionConfig,
        delegateDecorators: ConversationDelegateDecorators? = null,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine = conversationCaptureFactory,
    ): ConversationRuntimeOwner = openConversationOwner(config, delegateDecorators, captureFactory,
        owners.ownershipVersion.value) { true } ?: throw CancellationException("Stale conversation configuration")

    internal suspend fun createConversationOwnerIfUnowned(
        config: ConversationSessionConfig,
        delegateDecorators: ConversationDelegateDecorators? = null,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine = conversationCaptureFactory,
    ): ConversationRuntimeOwner? = openConversationOwner(config, delegateDecorators, captureFactory, null) { true }

    internal suspend fun openConversationOwner(
        config: ConversationSessionConfig,
        delegateDecorators: ConversationDelegateDecorators?,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine,
        initialVersion: Long?, active: () -> Boolean,
    ): ConversationRuntimeOwner? = owners.open(initialVersion, { isFresh(active) { matches(it, config) } }) {
        val selected = RecognitionSelection.forBackend(config.speechRecognitionBackend)
        requireConversationValid(checkNotNull(loadedSettings()), selected)
        buildConversationOwner(config, captureFactory, selected, delegateDecorators)
    }

    private suspend fun buildConversationOwner(
        config: ConversationSessionConfig,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine,
        selected: RecognitionSelection,
        delegateDecorators: ConversationDelegateDecorators?,
    ): ConversationRuntimeOwner {
        val ownerScope = CoroutineScope(SupervisorJob(job) + Dispatchers.Main.immediate)
        var models: ConversationModelRepository? = null
        var translation: TranslationEngine? = null
        var capture: SpeechCaptureEngine? = null
        var recognition: ConversationRecognitionEngine? = null
        var output: ConversationSpeechOutput? = null
        try {
            val local = selected == RecognitionSelection.TINY_ASR
            models = SelectedSpeechResources.forConversation(speechModels, config,
                if (local) TinyAsr.modelIds(catalog, config.languages) else emptySet(),
                if (local) TinyAsr.bundledLanguages else emptySet())
            translation = translationLifetime.lease(config.engineId, config.pairs)
            capture = captureFactory(speechModels, config)
            require(selected == RecognitionSelection.forBackend(config.speechRecognitionBackend))
            recognition = selected.createEngine(context, speechModels, config.pairFor(config.languages.first()),
                config.speechRecognitionService, lifetime = recognitionLifetime)
            output = when (config.speechOutputBackend) {
                SpeechOutputBackend.SYSTEM_OFFLINE -> SystemConversationSpeechOutput(context, config)
                SpeechOutputBackend.PIPER -> SherpaConversationSpeechOutput(context, speechModels, config)
            }
            return ConversationRuntimeOwner(config, models, capture, recognition, translation, output, ownerScope,
                speechOutputEnabled = settings.current().speechOutputEnabled, delegateDecorators = delegateDecorators)
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try { capture?.closeAndJoin() } catch (closing: Throwable) {
                    appendReleaseFailure(failure, closing)
                }
                try { output?.closeAndJoin() } catch (closing: Throwable) {
                    appendReleaseFailure(failure, closing)
                }
                try { recognition?.closeAndJoin() } catch (closing: Throwable) {
                    appendReleaseFailure(failure, closing)
                }
                try { translation?.closeAndJoin() } catch (closing: Throwable) {
                    appendReleaseFailure(failure, closing)
                }
                try { models?.close() } catch (closing: Throwable) {
                    appendReleaseFailure(failure, closing)
                }
                ownerScope.cancel()
            }
            throw failure
        }
    }

    suspend fun conversationReady(owner: ConversationRuntimeOwner): Boolean = owners.use(owner) {
        owner.pipeline.throwIfReleaseFailed()
        val output = owner.pipeline.checkSpeechOutput()
        (!owner.pipeline.speechOutputEnabled.value || output == SpeechOutputReadiness.READY) &&
            owner.models.isConversationReady(owner.pipeline.speechOutputEnabled.value) && owner.translation.modelAvailability() == ModelAvailability.READY
    } ?: false

    suspend fun prepareConversation(owner: ConversationRuntimeOwner): Boolean = owners.use(owner) {
        owner.pipeline.throwIfReleaseFailed()
        owner.models.install(owner.pipeline.speechOutputEnabled.value)
        val recognitionPending = when (owner.recognition.readinessState.value) {
            SpeechRecognitionReadiness.SCHEDULED, SpeechRecognitionReadiness.DOWNLOADING,
            SpeechRecognitionReadiness.DOWNLOAD_FAILED -> true
            else -> false
        }
        val translationReady = owner.translation.prepare() == ModelAvailability.READY
        val output = if (translationReady) owner.pipeline.checkSpeechOutput() else null
        translationReady && (!owner.pipeline.speechOutputEnabled.value || output == SpeechOutputReadiness.READY) && !recognitionPending &&
            owner.models.isConversationReady(owner.pipeline.speechOutputEnabled.value)
    } ?: false

    suspend fun startConversation(owner: ConversationRuntimeOwner): Boolean = owners.use(owner) { owner.pipeline.start() } ?: false

    suspend fun <T> useText(owner: TextRuntimeOwner, operation: suspend (TranslationEngine) -> T): T? =
        owners.use(owner) { owner.operation { operation(owner.translation) } }

    suspend fun release(owner: RuntimeOwner) = owners.release(owner)

    suspend fun closeAndJoin() {
        val result = withContext(NonCancellable) {
            closed = true
            leaveForeground()
            closeLock.withLock {
                closeResult?.let { return@withLock it }
                var failure: Throwable? = null
                try { owners.closeAndJoin() } catch (closing: Throwable) {
                    failure = appendReleaseFailure(failure, closing)
                }
                try { translationLifetime.closeAndJoin() } catch (closing: Throwable) {
                    failure = appendReleaseFailure(failure, closing)
                }
                try { settings.closeAndJoin() } catch (closing: Throwable) {
                    failure = appendReleaseFailure(failure, closing)
                }
                try { speechModels.close() } catch (closing: Throwable) {
                    failure = appendReleaseFailure(failure, closing)
                }
                try { job.cancelAndJoin() } catch (closing: Throwable) {
                    failure = appendReleaseFailure(failure, closing)
                }
                synchronized(Companion) { if (instance === this@AppRuntime) instance = null }
                (if (failure == null) Result.success(Unit) else Result.failure(requireNotNull(failure)))
                    .also { closeResult = it }
            }
        }
        result.getOrThrow()
    }

    private fun requireValid(current: AppSettings) {
        val problems = validationProblems(current)
        if (problems.isNotEmpty()) throw InvalidConfigurationException(problems.first())
    }

    private fun requireTextValid(current: AppSettings) {
        textProblems(current).firstOrNull()?.let { throw InvalidConfigurationException(it) }
    }

    private fun requireConversationValid(current: AppSettings, selected: RecognitionSelection) {
        validator.conversationProblems(current, selected).firstOrNull()?.let { throw InvalidConfigurationException(it) }
    }

    internal fun matches(settings: AppSettings, config: ConversationSessionConfig): Boolean =
        config.languages.size == 2 &&
            settings.languagePair.source == config.languages[0] && settings.languagePair.target == config.languages[1] &&
            settings.speechOutputBackend == config.speechOutputBackend && settings.translationEngineId == config.engineId &&
            settings.speechRecognitionBackend == config.speechRecognitionBackend &&
            settings.speechRecognitionService == config.speechRecognitionService &&
            settings.vadModelId == config.vadModelId &&
            settings.vadMinSilenceMs == config.vadMinSilenceMs && settings.ttsSpeedPercent == config.ttsSpeedPercent

    companion object {
        @Volatile private var instance: AppRuntime? = null
        fun get(context: Context): AppRuntime = instance ?: synchronized(this) {
            instance ?: AppRuntime(context).also { instance = it }
        }
    }
}

internal class SpeechOutputUnavailableException(val readiness: SpeechOutputReadiness) :
    IllegalStateException("Speech output is unavailable")

/** Pure metadata validation: no provider factories, installed-data probes, digests, downloads or JNI. */
internal class SettingsValidator(
    private val catalog: SpeechModelCatalog,
    private val engineIds: Set<String>,
    private val capability: (String, LanguagePair) -> TranslationCapability,
    private val systemRecognition: (LanguageId) -> Boolean = AndroidSpeechLocales::supportsRecognition,
    private val systemOutput: (LanguageId) -> Boolean = AndroidSpeechLocales::supportsOutput,
) {
    fun textProblems(settings: AppSettings): List<ConfigurationProblem> =
        pairProblems(settings.translationEngineId, settings.languagePair)

    /** Saved settings and Text do not require voice-language coverage. */
    fun problems(settings: AppSettings): List<ConfigurationProblem> =
        speechProblems(settings, settings.languagePair, RecognitionSelection.forBackend(settings.speechRecognitionBackend), emptySet()).toList()

    private fun speechProblems(
        settings: AppSettings, pair: LanguagePair, recognition: RecognitionSelection, recognitionLanguages: Set<LanguageId>,
    ): LinkedHashSet<ConfigurationProblem> {
        val result = LinkedHashSet(pairProblems(settings.translationEngineId, pair))
        modelProblem(settings.vadModelId, SpeechModelRole.VAD, emptySet())?.let(result::add)
        val supported = if (recognition == RecognitionSelection.TINY_ASR)
            recognitionLanguages.all { TinyAsr.supports(catalog, it) } else recognitionLanguages.all(systemRecognition)
        if (!supported) result += ConfigurationProblem.INCOMPATIBLE_MODEL
        if (settings.vadMinSilenceMs !in VAD_MIN_SILENCE_MS_RANGE) result += ConfigurationProblem.INVALID_SILENCE
        if (settings.ttsSpeedPercent !in TTS_SPEED_PERCENT_RANGE) result += ConfigurationProblem.INVALID_SPEED
        return result
    }

    fun listeningProblems(
        settings: AppSettings,
        recognition: RecognitionSelection = RecognitionSelection.forBackend(settings.speechRecognitionBackend),
        rolling: Boolean = false,
    ): List<ConfigurationProblem> {
        val pair = settings.listeningLanguagePair ?: settings.languagePair
        val languages = if (rolling || recognition == RecognitionSelection.SYSTEM_OFFLINE)
            setOf(pair.source, pair.target) else setOf(pair.source)
        return speechProblems(settings, pair, recognition, languages).toList()
    }

    fun conversationProblems(
        settings: AppSettings,
        recognition: RecognitionSelection = RecognitionSelection.forBackend(settings.speechRecognitionBackend),
    ): List<ConfigurationProblem> {
        val languages = setOf(settings.languagePair.source, settings.languagePair.target)
        val result = speechProblems(settings, settings.languagePair, recognition, languages)
        val engine = settings.translationEngineId
        if (engine in engineIds && capability(engine, settings.languagePair.reverse()) == TranslationCapability.Unsupported) {
            result += ConfigurationProblem.UNSUPPORTED_PAIR
        }
        if (settings.speechOutputEnabled) languages.forEach { language ->
            outputProblem(settings.speechOutputBackend, language)?.let(result::add)
        }
        return result.toList()
    }

    /** Enabling output checks only the two voices, even if the current session is muted. */
    fun speechOutputProblem(settings: AppSettings): ConfigurationProblem? =
        outputProblem(settings.speechOutputBackend, settings.languagePair.source)
            ?: outputProblem(settings.speechOutputBackend, settings.languagePair.target)

    private fun outputProblem(backend: SpeechOutputBackend, language: LanguageId): ConfigurationProblem? =
        when (backend) {
            SpeechOutputBackend.PIPER ->
                modelProblem(RecommendedConversationVoices.modelId(language), SpeechModelRole.TTS, setOf(language))
            SpeechOutputBackend.SYSTEM_OFFLINE ->
                if (systemOutput(language)) null else ConfigurationProblem.UNSUPPORTED_VOICE
        }

    /** Coverage labels are metadata, not an assertion that models/voice data have been installed. */
    fun conversationLanguageCoverage(settings: AppSettings): Set<LanguageId> {
        val local = RecognitionSelection.forBackend(settings.speechRecognitionBackend) == RecognitionSelection.TINY_ASR
        return LanguageCatalog.entries.asSequence().map { it.id }.filter { language ->
            val supported = if (local) TinyAsr.supports(catalog, language) else systemRecognition(language)
            supported && (!settings.speechOutputEnabled || outputProblem(settings.speechOutputBackend, language) == null)
        }.toSet()
    }

    private fun pairProblems(engine: String, pair: LanguagePair): List<ConfigurationProblem> {
        val result = ArrayList<ConfigurationProblem>(2)
        if (LanguageCatalog.find(pair.source) == null || LanguageCatalog.find(pair.target) == null) {
            result += ConfigurationProblem.UNKNOWN_LANGUAGE
        }
        if (engine !in engineIds) result += ConfigurationProblem.UNKNOWN_ENGINE
        else if (capability(engine, pair) == TranslationCapability.Unsupported) result += ConfigurationProblem.UNSUPPORTED_PAIR
        return result
    }

    private fun modelProblem(id: String?, role: SpeechModelRole, languages: Set<LanguageId>): ConfigurationProblem? {
        val definition = catalog.models.firstOrNull { it.id == id }
            ?: return if (id == null && role == SpeechModelRole.TTS) ConfigurationProblem.UNSUPPORTED_VOICE
            else ConfigurationProblem.UNKNOWN_MODEL
        return if (definition.role != role || (role != SpeechModelRole.VAD && !definition.languages.containsAll(languages))) {
            ConfigurationProblem.INCOMPATIBLE_MODEL
        } else null
    }

}
