package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem
import io.github.ngoroth.offlinetranslator.core.InvalidConfigurationException
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.AppSettings
import io.github.ngoroth.offlinetranslator.core.TranslationCapability
import io.github.ngoroth.offlinetranslator.core.TranslationEngine
import io.github.ngoroth.offlinetranslator.core.TranslationProviderDescriptor
import io.github.ngoroth.offlinetranslator.core.requireSupported
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine

/** Only compiled, real providers can own inference resources. */
class TranslationEngineRegistry internal constructor(registrations: List<Registration>) {
    internal class Registration(
        val descriptor: TranslationProviderDescriptor,
        val capability: (LanguagePair) -> TranslationCapability,
        val supportsArtifactUpdate: Boolean = false,
        val sharesModelAcrossDirections: Boolean = false,
        val createForOverlappedListening: ((Set<LanguagePair>) -> TranslationEngine)? = null,
        val create: (Set<LanguagePair>) -> TranslationEngine,
    )

    private val registrations = registrations.toList()

    init {
        require(this.registrations.map { it.descriptor.id }.distinct().size == this.registrations.size)
    }

    internal constructor(factory: (Set<LanguagePair>) -> TranslationEngine) : this(
        listOf(
            Registration(TencentTranslationEngine.descriptor, TencentTranslationEngine::capability, sharesModelAcrossDirections = true, create = factory),
            Registration(MozillaTranslationEngine.descriptor, MozillaTranslationEngine::capability, create = factory),
        ),
    )

    constructor(artifacts: TencentArtifactPreparation, preparation: MozillaTranslationPreparation) : this(
        listOf(
            Registration(TencentTranslationEngine.descriptor, TencentTranslationEngine::capability,
                sharesModelAcrossDirections = true,
                createForOverlappedListening = { pairs -> TencentTranslationEngine(pairs, artifacts, overlapListeningStages = true) },
                create = { pairs -> TencentTranslationEngine(pairs, artifacts) }),
            Registration(MozillaTranslationEngine.descriptor, { MozillaTranslationEngine.capability(it) }) { pairs ->
                MozillaTranslationEngine(pairs, preparation)
            },
        ),
    )

    val descriptors: List<TranslationProviderDescriptor> = this.registrations.map { it.descriptor }

    private fun registration(id: String): Registration = registrations.firstOrNull { it.descriptor.id == id }
        ?: throw InvalidConfigurationException(ConfigurationProblem.UNKNOWN_ENGINE)

    fun descriptor(id: String): TranslationProviderDescriptor = registration(id).descriptor

    internal fun supportsArtifactUpdate(id: String): Boolean = registration(id).supportsArtifactUpdate

    internal fun sharesModelAcrossDirections(id: String): Boolean = registration(id).sharesModelAcrossDirections

    internal fun supportsOverlappedListening(id: String): Boolean = registration(id).createForOverlappedListening != null

    fun capability(engineId: String, pair: LanguagePair): TranslationCapability =
        registration(engineId).capability(pair)

    /** Both released providers support both directions between every pair of their endpoints. */
    internal fun languages(id: String) = if (registrations.none { it.descriptor.id == id }) emptyList()
    else LanguageCatalog.entries.filter { entry ->
        entry.id == LanguageCatalog.ENGLISH ||
            capability(id, LanguagePair(entry.id, LanguageCatalog.ENGLISH)) != TranslationCapability.Unsupported
    }

    internal fun selectTranslator(settings: AppSettings, id: String): AppSettings {
        if (settings.translationEngineId == id || registrations.none { it.descriptor.id == id }) {
            return settings.copy(translationEngineId = id)
        }
        fun supported(pair: LanguagePair) = capability(id, pair) != TranslationCapability.Unsupported
        val shared = settings.languagePair.takeIf(::supported) ?: AppSettings().languagePair
        return settings.copy(translationEngineId = id, languagePair = shared,
            listeningLanguagePair = settings.listeningLanguagePair?.let { if (supported(it)) it else shared })
    }

    internal fun validate(engineId: String, pairs: Set<LanguagePair>) {
        descriptor(engineId)
        require(pairs.isNotEmpty() && pairs.size <= 2) { "Select one or two directed translation pairs" }
        pairs.forEach { capability(engineId, it).requireSupported() }
    }

    fun create(engineId: String, pairs: Set<LanguagePair>, overlapListeningStages: Boolean = false): TranslationEngine {
        val selected = pairs.toSet()
        validate(engineId, selected)
        val entry = registration(engineId)
        val factory = if (overlapListeningStages) checkNotNull(entry.createForOverlappedListening) else entry.create
        return factory(selected)
    }
}
