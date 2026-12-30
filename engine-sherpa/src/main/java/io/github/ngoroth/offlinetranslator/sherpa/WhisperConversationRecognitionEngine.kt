package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognitionResult
import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognizer

import io.github.ngoroth.offlinetranslator.core.ConversationRecognitionEngineWithParts
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelDefinition
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

/** Explicit Whisper model qualification; not selected by the app. */
class WhisperConversationRecognitionEngine private constructor(
    private val delegate: NativeConversationRecognitionEngine,
) : ConversationRecognitionEngineWithParts by delegate {
    constructor(
        store: SpeechModelStore, pair: LanguagePair, listening: Boolean = false,
        overlapListeningStages: Boolean = false, modelId: String = MODEL_ID,
    ) : this(
        store, pair, selectedDefinition(store.catalog, pair, modelId, listening),
        listening, overlapListeningStages,
    )

    private constructor(
        store: SpeechModelStore, pair: LanguagePair, definition: SpeechModelDefinition,
        listening: Boolean, overlapListeningStages: Boolean,
        packages: Set<String> = definition.requiredRefs.mapTo(linkedSetOf()) { it.packageId },
    ) : this(NativeConversationRecognitionEngine(
        pair = pair,
        ready = { store.availability(packages) },
        installSelected = { store.install(packages) },
        createRecognizer = { SherpaModelFactories.createWhisperRecognizer(store, definition, pair, listening, overlapListeningStages) },
        listening = listening,
        trailingSilence = { count -> if (count <= 40_000) 6_400 else 0 },
    ))

    override suspend fun recognize(segment: SpeechSegment) = delegate.recognize(segment)
    override suspend fun recognizePart(segment: SpeechSegment) = delegate.recognizePart(segment)
    override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment) = delegate.recognizeJoined(first, second)

    companion object {
        const val MODEL_ID = "asr-whisper-small-multilingual-int8"

        internal fun selectedDefinition(
            catalog: SpeechModelCatalog, pair: LanguagePair, modelId: String = MODEL_ID, listening: Boolean = false,
        ): SpeechModelDefinition {
            return catalog.model(modelId).also { definition ->
                val adapter = definition.adapter as? SherpaSpeechModelAdapter.WhisperMultilingual
                    ?: error("Selected model is not a multilingual Whisper ASR")
                require(definition.role == SpeechModelRole.ASR && definition.sampleRateHz == SpeechSegment.SAMPLE_RATE_HZ)
                definition.requireWhisperCoverage(pair, sourceOnly = listening)
                require(definition.requiredRefs == listOf(adapter.encoder, adapter.decoder, adapter.tokens)) {
                    "Selected Whisper model dependencies are incomplete"
                }
            }
        }
    }
}
