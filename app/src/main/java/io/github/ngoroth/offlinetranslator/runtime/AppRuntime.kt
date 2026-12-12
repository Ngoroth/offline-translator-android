package io.github.ngoroth.offlinetranslator.runtime

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.settings.AppSettingsRepository
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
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
    val catalog: SpeechModelCatalog get() = speechModels.catalog
    private val tencentArtifacts = io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation(this.context)
    private val mozillaPreparation = io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationPreparation(this.context)
    val registry = TranslationEngineRegistry(tencentArtifacts, mozillaPreparation)
    private val translationLifetime = TranslationEngineLifetime(scope, registry)
    internal val owners = RuntimeOwnerController(scope)

    fun enterForeground() = translationLifetime.enterForeground()
    fun leaveForeground() = translationLifetime.leaveForeground()
    fun trimMemory() = translationLifetime.trimMemory()
    internal val conversationCaptureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine =
        { store, selected -> SherpaSpeechCaptureEngine(this.context, store, selected.vadModelId, selected.vadMinSilenceMs) }
    internal val listeningCaptureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine =
        { store, config -> SherpaSpeechCaptureEngine(this.context, store, config.vadModelId, config.vadMinSilenceMs,
            listening = true) }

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
                speechRecognitionBackend = value.speechRecognitionBackend,
                speechRecognitionService = value.speechRecognitionService,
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
        val without = conversationProblems(current.copy(speechOutputEnabled = false)).toSet()
        return conversationProblems(current.copy(speechOutputEnabled = true)).firstOrNull { it !in without }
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

    /** The route releases its owner first; this commit cannot steal a subsequent contender. */
    suspend fun updateLanguagePair(expectedPair: LanguagePair, selectedPair: LanguagePair): Boolean {
        check(!closed)
        return owners.saveIfUnowned {
            val latest = settings.current()
            if (latest.languagePair != expectedPair) return@saveIfUnowned false
            if (latest.languagePair == selectedPair) return@saveIfUnowned true
            val changed = latest.copy(languagePair = selectedPair)
            requireValid(changed)
            coroutineContext.ensureActive()
            translationLifetime.invalidateSelection(changed.translationEngineId, changed.languagePair)
            settings.save(changed)
            true
        }
    }

    internal suspend fun updateListeningLanguagePair(expected: LanguagePair?, selected: LanguagePair?, isFresh: () -> Boolean): Boolean =
        owners.saveIfUnowned {
            check(!closed)
            require(selected == null || LanguageCatalog.find(selected.source) != null && LanguageCatalog.find(selected.target) != null)
            settings.updateListeningLanguagePair(expected, selected, isFresh)
        }

    suspend fun createTextOwner(config: TextRuntimeConfig): TextRuntimeOwner = owners.replace {
        check(!closed)
        val current = settings.current()
        requireTextValid(current)
        if (current.textConfig() != config) throw CancellationException("Stale text configuration")
        TextRuntimeOwner(config, translationLifetime.lease(config.engineId, setOf(config.pair)))
    }

    suspend fun createTextOwnerIfUnowned(config: TextRuntimeConfig): TextRuntimeOwner? = owners.createIfUnowned(
        isFresh = {
            check(!closed)
            val current = settings.current()
            if (current.textConfig() != config) false else {
                requireTextValid(current)
                true
            }
        },
        build = { TextRuntimeOwner(config, translationLifetime.lease(config.engineId, setOf(config.pair))) },
    )

    internal fun listeningProblem(settings: AppSettings): ConfigurationProblem? = validator.listeningProblems(settings).firstOrNull()

    internal suspend fun createListeningOwner(
        expected: AppSettings,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine,
        isFresh: () -> Boolean,
        observeTranslation: ((ListeningTranslationLease) -> ListeningTranslationLease)? = null,
        observeRecognition: ((ConversationRecognitionEngine) -> ConversationRecognitionEngine)? = null,
    ): ListeningRuntimeOwner? {
        val selected = RecognitionSelection.forBackend(expected.speechRecognitionBackend)
        return owners.createIfUnowned(isFresh = {
            !closed && isFresh() && settings.current() == expected && validator.listeningProblems(expected, selected).isEmpty()
        }) {
            val pair = requireNotNull(expected.listeningLanguagePair)
            val config = expected.copy(languagePair = pair).conversationConfig()
            val scope = CoroutineScope(SupervisorJob(job) + Dispatchers.Main.immediate)
            var models: ConversationModelRepository? = null
            var translation: ListeningTranslationLease? = null
            var capture: SpeechCaptureEngine? = null
            var recognition: ConversationRecognitionEngine? = null
            try {
                capture = captureFactory(speechModels, config)
                val rollingModelId = (capture as? SherpaSpeechCaptureEngine)?.rollingWhisperModelId
                val streaming = rollingModelId != null
                if (rollingModelId != null) {
                    require(rollingModelId == selected.modelId) { "Rolling capture must use the selected recognition model" }
                    validator.listeningProblems(expected, selected, rolling = true).firstOrNull()?.let {
                        throw InvalidConfigurationException(it)
                    }
                }
                val overlap = !streaming && selected.segmentedListeningOverlap && registry.supportsOverlappedListening(config.engineId)
                val lease = translationLifetime.listeningLease(config.engineId, pair, overlap)
                translation = lease
                val observedLease = observeTranslation?.invoke(lease) ?: lease
                translation = observedLease
                models = SelectedSpeechResources.forListening(speechModels, config, selected.modelId, rolling = streaming)
                if (!streaming) {
                    val engine = selected.createEngine(context, speechModels, config, listening = true, overlapListeningStages = overlap)
                    recognition = engine
                    recognition = observeRecognition?.invoke(engine) ?: engine
                }
                ListeningRuntimeOwner(pair, capture, recognition, models, observedLease, scope,
                    streaming = streaming, streamObserver = (capture as? SherpaSpeechCaptureEngine)?.streamObserver,
                    initialPreview = !streaming && selected.segmentedListeningPreview, overlapListeningStages = overlap)
            } catch (failure: Throwable) {
                withContext(NonCancellable) {
                    suspend fun release(action: suspend () -> Unit) {
                        try { action() } catch (closing: Throwable) { appendReleaseFailure(failure, closing) }
                    }
                    release { capture?.closeAndJoin() }; release { recognition?.closeAndJoin() }
                    release { translation?.closeAndJoin() }; release { models?.close() }
                    scope.cancel()
                }
                throw failure
            }
        }
    }

    internal suspend fun createConversationOwner(
        config: ConversationSessionConfig,
        delegateDecorators: ConversationDelegateDecorators? = null,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine = conversationCaptureFactory,
    ): ConversationRuntimeOwner = owners.replace {
        check(!closed)
        val current = settings.current()
        val selected = RecognitionSelection.forBackend(current.speechRecognitionBackend)
        requireConversationValid(current, selected)
        if (!matches(current, config)) throw CancellationException("Stale conversation configuration")
        buildConversationOwner(config, captureFactory, selected, delegateDecorators)
    }

    internal suspend fun createConversationOwnerIfUnowned(
        config: ConversationSessionConfig,
        delegateDecorators: ConversationDelegateDecorators? = null,
        captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine = conversationCaptureFactory,
    ): ConversationRuntimeOwner? {
        val selected = RecognitionSelection.forBackend(config.speechRecognitionBackend)
        return owners.createIfUnowned(isFresh = {
            check(!closed)
            val current = settings.current()
            if (!matches(current, config)) false else {
                requireConversationValid(current, selected)
                true
            }
        }) { buildConversationOwner(config, captureFactory, selected, delegateDecorators) }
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
            models = SelectedSpeechResources.forConversation(speechModels, config, selected.modelId?.let { setOf(it) }.orEmpty())
            translation = translationLifetime.lease(config.engineId, config.pairs)
            capture = captureFactory(speechModels, config)
            recognition = selected.createEngine(context, speechModels, config)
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
            translationLifetime.leaveForeground()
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
        recognition.modelId?.let { id ->
            modelProblem(id, SpeechModelRole.ASR, recognitionLanguages)?.let(result::add)
        }
        if (settings.vadMinSilenceMs !in 300..1500) result += ConfigurationProblem.INVALID_SILENCE
        if (settings.ttsSpeedPercent !in 75..125) result += ConfigurationProblem.INVALID_SPEED
        return result
    }

    fun listeningProblems(
        settings: AppSettings,
        recognition: RecognitionSelection = RecognitionSelection.forBackend(settings.speechRecognitionBackend),
        rolling: Boolean = false,
    ): List<ConfigurationProblem> {
        val pair = settings.listeningLanguagePair ?: settings.languagePair
        val languages = if (rolling) setOf(pair.source, pair.target) else setOf(pair.source)
        return speechProblems(settings, pair, recognition, languages).toList()
    }

    fun conversationProblems(
        settings: AppSettings,
        recognition: RecognitionSelection = RecognitionSelection.forBackend(settings.speechRecognitionBackend),
    ): List<ConfigurationProblem> {
        val languages = setOf(settings.languagePair.source, settings.languagePair.target)
        val result = speechProblems(settings, settings.languagePair, recognition, languages)
        result += pairProblems(settings.translationEngineId, settings.languagePair.reverse())
        languages.forEach { language ->
            if (settings.speechOutputEnabled && settings.speechOutputBackend == SpeechOutputBackend.PIPER) {
                modelProblem(RecommendedConversationVoices.modelId(language), SpeechModelRole.TTS, setOf(language))?.let(result::add)
            } else if (settings.speechOutputEnabled && LanguageCatalog.find(language) == null) {
                result += ConfigurationProblem.UNSUPPORTED_VOICE
            }
        }
        return result.toList()
    }

    /** Coverage labels are metadata, not an assertion that models/voice data have been installed. */
    fun conversationLanguageCoverage(settings: AppSettings): Set<LanguageId> {
        val modelId = RecognitionSelection.forBackend(settings.speechRecognitionBackend).modelId
        return LanguageCatalog.entries.asSequence().map { it.id }.filter { language ->
            val recognitionSupported = modelId == null || modelProblem(modelId, SpeechModelRole.ASR, setOf(language)) == null
            recognitionSupported && if (settings.speechOutputEnabled && settings.speechOutputBackend == SpeechOutputBackend.PIPER) {
                modelProblem(RecommendedConversationVoices.modelId(language), SpeechModelRole.TTS, setOf(language)) == null
            } else true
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
