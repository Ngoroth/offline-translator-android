package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.ListeningRuntimeOwner
import io.github.ngoroth.offlinetranslator.runtime.TranslationEngineLifetime
import io.github.ngoroth.offlinetranslator.runtime.TranslationEngineRegistry
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ListeningScreenTest {
    @Test fun segmentedOwnerShowsCurrentPrefixThroughStopAndNeverPromotesFailedOrRetiredText() =
        prefixThroughStop(overlap = false)

    @Test fun overlappingOwnerKeepsFittingPrefixThroughStopOnCompactScreen() =
        prefixThroughStop(overlap = true)

    private fun prefixThroughStop(overlap: Boolean) {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        data class Request(val text: String, val prefix: (String) -> Unit, val result: CompletableDeferred<String>)
        val requests = Channel<Request>(1)
        val longPreview = "Ждите у входа. ".repeat(60).trim()
        val factory = { _: Set<LanguagePair> ->
            object : TranslationEngine, ListeningPrefixTranslation {
                override val preparation = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
                override suspend fun modelAvailability() = ModelAvailability.READY
                override suspend fun prepare() = ModelAvailability.READY
                override suspend fun translate(pair: LanguagePair, text: String): String {
                    check(text == "source-1")
                    return "У входа"
                }
                override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                    if (text == "source-1" && overlap) return longPreview
                    val result = CompletableDeferred<String>()
                    requests.send(Request(text, onPrefix, result))
                    return result.await()
                }
                override fun close() = Unit
            }
        }
        val registry = TranslationEngineRegistry(listOf(TranslationEngineRegistry.Registration(
            TencentTranslationEngine.descriptor, TencentTranslationEngine::capability,
            createForOverlappedListening = factory, create = factory,
        )))
        val lifetime = TranslationEngineLifetime(scope, registry)
        val lease = lifetime.listeningLease("tencent", pair, overlap)
        lateinit var captureListener: SpeechCaptureListener
        val capture = object : SpeechCaptureEngine {
            override suspend fun start(listener: SpeechCaptureListener) { captureListener = listener }
            override fun interruptCurrent() = Unit
            override suspend fun stop(flush: Boolean): SpeechSegment? = null
            override fun close() = Unit
        }
        val recognition = object : ConversationRecognitionEngine {
            override val readinessState = MutableStateFlow(SpeechRecognitionReadiness.READY)
            override suspend fun readiness() = readinessState.value
            override suspend fun prepare() = Unit
            override suspend fun install() = Unit
            override suspend fun recognize(segment: SpeechSegment) = RecognizedUtterance(pair, "source-${segment.copyPcm().first()}")
            override fun close() = Unit
        }
        val models = object : ConversationModelRepository {
            override val models = MutableStateFlow(emptyList<SpeechModelStatus>())
            override val downloadPackages = models
            override suspend fun isConversationReady(speechOutputRequired: Boolean) = true
            override suspend fun install(speechOutputRequired: Boolean) = Unit
            override fun close() = Unit
        }
        val owner = ListeningRuntimeOwner(pair, capture, recognition, models, lease, scope,
            streaming = false, streamObserver = null, initialPreview = true, overlapListeningStages = overlap)
        val pipeline = owner.pipeline
        fun start() = runBlocking {
            assertEquals(ModelAvailability.READY, lease.prepareLocal())
            assertTrue(pipeline.start(pair))
        }
        fun emit(value: Short) = captureListener.onSegment(SpeechSegment.fromPcm(shortArrayOf(value)))
        fun request(text: String) = runBlocking {
            withTimeout(5_000) { requests.receive() }.also { assertEquals(text, it.text) }
        }
        val draft = compose.onNodeWithTag("listening_draft")
        try {
            compose.setContent {
                val state by pipeline.state.collectAsState()
                MaterialTheme {
                    Box(if (overlap) Modifier.width(320.dp).height(360.dp) else Modifier) {
                        ListeningScreen(pair, state, true, false, state.captureActive, {}, {},
                            listeningDraftEpoch = lease.listeningDraftEpoch) {}
                    }
                }
            }
            start()
            val segmented = captureListener as ListeningDraftCaptureListener
            segmented.onListeningDraft(ListeningDraftSnapshot.fromPcm(0, 1, shortArrayOf(1), 0, 1))
            if (overlap) {
                compose.waitUntil(5_000) { pipeline.state.value.listeningDraft?.translation == longPreview }
                draft.assertDoesNotExist()
            } else draft.assertIsDisplayed().assertTextContains("У входа")
            emit(2)
            val first = request("source-2")
            first.prefix("Ждите")
            draft.assertIsDisplayed().assertTextContains("Ждите")
            val firstId = requireNotNull(pipeline.state.value.listeningDraft?.itemId)
            compose.onNodeWithTag("listening_draft_$firstId").assertIsDisplayed()
            emit(3)
            segmented.onListeningDraft(ListeningDraftSnapshot.fromPcm(1, 3, shortArrayOf(3), 0, 1))
            runBlocking { pipeline.stop() }
            draft.assertIsDisplayed().assertTextContains("Ждите")
            compose.onNodeWithTag("listening_row_$firstId").assertDoesNotExist()
            first.prefix("Ждите у входа")
            draft.assertIsDisplayed().assertTextContains("Ждите у входа")
            first.result.complete("Ждите у главного входа.")
            val second = request("source-3")
            second.prefix("Поверните")
            first.prefix("Старое указание")
            compose.onNodeWithTag("listening_row_$firstId").assertIsDisplayed().assertTextContains("Ждите у главного входа.")
            draft.assertIsDisplayed().assertTextContains("Поверните")
            second.result.completeExceptionally(TranslationFailure.RuntimeLoad())
            compose.waitUntil(5_000) { !pipeline.state.value.sessionActive }
            second.prefix("Неверный поворот")
            draft.assertDoesNotExist()
            assertEquals(listOf("Ждите у главного входа.", null), pipeline.state.value.transcripts.map { it.translation })
            val failed = pipeline.state.value.transcripts.last()
            assertEquals(SpeechTranscriptStatus.ERROR, failed.status)
            assertEquals(1, pipeline.state.value.droppedSegments)
            val gap = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.listening_gap)
            compose.onNodeWithTag("listening_row_${failed.id}").assertIsDisplayed().assertTextContains(gap)
            compose.onNode(hasText(gap) and !hasAnyAncestor(hasTestTag("listening_feed"))).assertIsDisplayed()

            start()
            compose.onNodeWithText(gap).assertDoesNotExist()
            emit(4)
            val retired = request("source-4")
            retired.prefix("Проход")
            draft.assertIsDisplayed().assertTextContains("Проход")
            lifetime.trimMemory()
            retired.prefix("Устаревший проход")
            retired.result.complete("Не показывать")
            compose.waitUntil(5_000) { !pipeline.state.value.sessionActive }
            draft.assertDoesNotExist()
            assertNull(pipeline.state.value.transcripts.single().translation)
            assertEquals(SpeechFailureStage.TRANSLATION, pipeline.state.value.error?.stage)
        } finally {
            runBlocking { owner.closeAndJoin().getOrThrow(); lifetime.closeAndJoin() }
        }
    }

    @Test fun followingKeepsFullInkAndAnchorsPromotionWithOverflowingHistory() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val id = 99L
        val cue = "Platform six."
        val epoch = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val rows = (1L..40L).map { SpeechTranscript(it, pair, translation = "Finished #$it", status = SpeechTranscriptStatus.COMPLETE) }
        fun draft(text: String) = ListeningDraft(text, 0, 72_000, 0, id)
        var state by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true,
            transcripts = rows, listeningDraft = draft(cue)))
        val drawn = mutableMapOf<String, Triple<TextLayoutResult, Offset, Rect>>()
        val viewports = mutableMapOf<String, Rect>()
        val observer = object : ListeningRenderObserver {
            override fun onStateApplied(state: SpeechPipelineState, fontScale: Float, density: Float) = Unit
            override fun onViewportPositioned(name: String, bounds: Rect) { viewports[name] = bounds }
            override fun onTextDrawn(tag: String, layout: TextLayoutResult, origin: Offset, clippedBounds: Rect) {
                drawn[tag] = Triple(layout, origin, clippedBounds)
            }
            override fun onTextRemoved(tag: String) { drawn.remove(tag) }
        }
        compose.setContent {
            CompositionLocalProvider(LocalListeningRenderObserver provides observer) {
                MaterialTheme { Box(Modifier.width(320.dp).height(640.dp)) {
                    ListeningScreen(pair, state, false, false, true, {}, {}, listeningDraftEpoch = epoch) {}
                } }
            }
        }
        fun verifyCue(tag: String): Float {
            compose.onNodeWithTag(tag).assertIsDisplayed()
            return compose.runOnIdle {
                val (layout, origin, clip) = drawn.getValue(tag)
                assertTrue("The text origin must be inside the actual body clip", origin.x > clip.left)
                assertTrue(layout.layoutInput.text.text.startsWith(cue))
                val local = requireNotNull(ListeningProductionIntegrationTest.rasterInk(layout))
                val ink = Rect(local.left + origin.x, local.top + origin.y, local.right + origin.x, local.bottom + origin.y)
                val unobscured = clip.intersect(viewports.getValue("feed")).intersect(viewports.getValue("screen"))
                val visible = if (tag == "listening_draft") unobscured.intersect(viewports.getValue("draft")) else unobscured
                assertTrue("Rasterized text must fit inside the actual clip: $ink vs $visible",
                    ListeningProductionIntegrationTest.hasFullInk(ink, visible))
                ink.top
            }
        }
        var top = verifyCue("listening_draft")
        val growth = listOf("$cue Staff will meet you near the red door.",
            "$cue Staff will meet you near the red door. Then go upstairs and turn left.")
        for (text in growth) {
            compose.runOnIdle { state = state.copy(listeningDraft = draft(text)) }
            val nextTop = verifyCue("listening_draft")
            // There is no room below the live end with overflowing history.
            // Reflow may move the cue up, but never clip or move it below the old anchor.
            assertTrue(nextTop <= top + 1f)
            top = nextTop
        }
        compose.runOnIdle {
            state = state.copy(captureActive = false, listeningDraft = null,
                transcripts = rows + SpeechTranscript(id, pair, translation = growth.last(), status = SpeechTranscriptStatus.COMPLETE))
        }
        assertEquals(top, verifyCue("listening_row_$id"), 1f)
        compose.onNodeWithTag("listening_action").assertIsDisplayed()
    }

    @Test fun qualifierGapWithholdsOldDirectiveUntilReplacementIsReady() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val epoch = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val replacement = CompletableDeferred<String>()
        val entered = CompletableDeferred<Unit>()
        val before = "Садитесь на шестой платформе."
        val after = "$before Но только по сигналу проводника."
        val priorText = "Идите к входу."
        val priorBlock = ListeningBlock("Go to the entrance.", 0, 16_000)
        val clarifying = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.listening_clarifying)
        val source = ListeningBlock("Board at platform six.", 0, 48_000)
        val qualified = source.copy(text = "${source.text} But only if the guard waves.", endSample = 72_000)
        val draws = mutableMapOf<String, Triple<TextLayoutResult, Offset, Rect>>()
        val clips = mutableMapOf<String, Rect>()
        val observer = object : ListeningRenderObserver {
            override fun onStateApplied(state: SpeechPipelineState, fontScale: Float, density: Float) = Unit
            override fun onViewportPositioned(name: String, bounds: Rect) { clips[name] = bounds }
            override fun onTextDrawn(tag: String, layout: TextLayoutResult, origin: Offset, clippedBounds: Rect) {
                draws[tag] = Triple(layout, origin, clippedBounds)
            }
            override fun onTextRemoved(tag: String) { draws.remove(tag) }
        }
        fun visibleInk(tag: String): Rect? = compose.runOnIdle {
            val (layout, origin, clip) = draws[tag] ?: return@runOnIdle null
            assertTrue("The text origin must be inside the actual body clip", origin.x > clip.left)
            val ink = ListeningProductionIntegrationTest.rasterInk(layout)?.translate(origin) ?: return@runOnIdle null
            val viewport = clip.intersect(clips.getValue("screen")).intersect(clips.getValue("feed"))
            val surface = if (tag == "listening_draft") viewport.intersect(clips.getValue("draft")) else viewport
            ink.takeIf { ListeningProductionIntegrationTest.hasFullInk(it, surface) }
        }
        lateinit var streamListener: ListeningStreamCaptureListener
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val capture = object : SpeechCaptureEngine {
            override suspend fun start(listener: SpeechCaptureListener) {
                streamListener = listener as ListeningStreamCaptureListener
            }
            override fun interruptCurrent() = Unit
            override suspend fun stop(flush: Boolean): SpeechSegment? = null
            override fun close() = Unit
        }
        val translation = object : TranslationEngine, ListeningDraftTranslation {
            override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
            override val listeningDraftEpoch = epoch
            override suspend fun modelAvailability() = ModelAvailability.READY
            override suspend fun prepare() = ModelAvailability.READY
            override suspend fun translate(pair: LanguagePair, text: String): String {
                assertEquals(priorBlock.text, text)
                return priorText
            }
            override suspend fun translateListeningDraft(epoch: Long, pair: LanguagePair, text: String,
                                                       onPrefix: ((String) -> Unit)?, admit: () -> Boolean): String {
                if (!admit()) throw CancellationException()
                if (text == source.text) return before
                entered.complete(Unit)
                return replacement.await()
            }
            override fun close() = Unit
        }
        val models = object : SpeechModelRepository {
            override val models = kotlinx.coroutines.flow.MutableStateFlow(emptyList<SpeechModelStatus>())
            override suspend fun install() = Unit
            override suspend fun isReady(pair: LanguagePair) = true
            override fun close() = Unit
        }
        val recognition = object : SpeechRecognitionEngine {
            override suspend fun recognize(pair: LanguagePair, segment: SpeechSegment) = error("Already recognized")
            override fun close() = Unit
        }
        val pipeline = SpeechToTextPipeline(capture, recognition, models, translation, owner,
            policy = SpeechSegmentPolicy.Listening, listeningDraftTranslation = translation, listeningStream = true)
        try {
            assertTrue(runBlocking { pipeline.start(pair) })
            assertTrue(streamListener.closeListeningBlock(priorBlock))
            compose.setContent {
                val state by pipeline.state.collectAsState()
                CompositionLocalProvider(LocalListeningRenderObserver provides observer) {
                    MaterialTheme { Box(Modifier.width(320.dp).height(640.dp)) {
                        ListeningScreen(pair, state, false, false, true, {}, {}, listeningDraftEpoch = epoch) {}
                    } }
                }
            }
            val priorRow = compose.onNodeWithText(priorText)
            priorRow.assertIsDisplayed()
            streamListener.refreshListeningBlock(source) { true }
            compose.onNodeWithTag("listening_draft").assertIsDisplayed().assertTextContains(before)
            val draftNode = compose.onNodeWithTag("listening_draft")
            val originalBounds = draftNode.fetchSemanticsNode().boundsInRoot
            val priorBounds = priorRow.fetchSemanticsNode().boundsInRoot
            val priorTag = "listening_row_${pipeline.state.value.transcripts.single().id}"
            val priorInk = requireNotNull(visibleInk(priorTag))
            val originalInk = requireNotNull(visibleInk("listening_draft"))
            val timeline = ListeningObservationTimeline()
            val initial = timeline.observe(System.nanoTime())
            streamListener.refreshListeningBlock(source.copy(endSample = 50_000)) { true }
            draftNode.assertTextContains(before)
            compose.onNodeWithText(clarifying).assertDoesNotExist()
            val id = requireNotNull(pipeline.state.value.listeningDraft?.itemId)
            streamListener.refreshListeningBlock(qualified) { true }
            runBlocking { withTimeout(5_000) { entered.await() } }
            val extendedBounds = qualified.copy(endSample = 74_000)
            streamListener.refreshListeningBlock(extendedBounds) { false }
            draftNode.assertIsDisplayed().assertTextContains(clarifying)
            assertEquals(id, pipeline.state.value.listeningDraft?.itemId)
            assertEquals(originalBounds, draftNode.fetchSemanticsNode().boundsInRoot)
            assertEquals(priorBounds, priorRow.fetchSemanticsNode().boundsInRoot)
            priorRow.assertIsDisplayed()
            assertEquals(priorInk, visibleInk(priorTag))
            compose.onNodeWithText(before).assertDoesNotExist()
            val interrupted = timeline.observe(System.nanoTime())
            val pendingInk = visibleInk("listening_draft")
            assertNull("Status must not be reported as translation ink", pendingInk)
            assertFalse(interrupted.canCarryCreditFrom(initial, continuouslyVisible = pendingInk != null))
            assertFalse(replacement.isCompleted)
            replacement.complete(after)
            compose.onNodeWithTag("listening_draft").assertIsDisplayed().assertTextContains(after)
            compose.onNodeWithText(clarifying).assertDoesNotExist()
            assertEquals(originalBounds.top, draftNode.fetchSemanticsNode().boundsInRoot.top, 1f)
            assertEquals(originalInk.top, requireNotNull(visibleInk("listening_draft")).top, 1f)
            priorRow.assertIsDisplayed()
            assertEquals(id, pipeline.state.value.listeningDraft?.itemId)
            assertEquals(extendedBounds.endSample, pipeline.state.value.listeningDraft?.endSampleExclusive)
            assertTrue(streamListener.closeListeningBlock(extendedBounds))
            runBlocking { pipeline.stop() }
            compose.onNodeWithTag("listening_row_$id").assertIsDisplayed().assertTextContains(after)
            compose.onNodeWithTag("listening_draft").assertDoesNotExist()
            assertEquals(listOf(priorText, after), pipeline.state.value.transcripts.map { it.translation })
        } finally {
            replacement.cancel()
            runBlocking { pipeline.clear() }
            owner.cancel()
        }
    }

    @get:Rule val compose = createComposeRule()
    @Test fun distinguishesMissingVadFromSpeechTransferAndLocalChecking() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        var checked by mutableStateOf(false)
        var stage by mutableStateOf(SpeechModelInstallState.MISSING)
        compose.setContent { MaterialTheme {
            ListeningPreparation(checked, false, stage != SpeechModelInstallState.MISSING, SpeechRecognitionReadiness.READY,
                TranslationPreparationState(TranslationPreparationPhase.READY), listOf(SpeechModelStatus("vad", "VAD", "", "", 100, stage, 25)))
        } }
        val missing = ctx.getString(R.string.model_vad_silero) + ": " + ctx.getString(R.string.model_prepare_hint)
        compose.onNodeWithText(ctx.getString(R.string.conversation_checking)).assertIsDisplayed()
        compose.onNodeWithText(missing).assertDoesNotExist()
        compose.runOnIdle { checked = true }
        compose.onNodeWithText(missing).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.conversation_resource_ready)).assertDoesNotExist()
        for ((state, label) in listOf(SpeechModelInstallState.DOWNLOADING to R.string.speech_downloading, SpeechModelInstallState.VERIFYING to R.string.speech_verifying)) {
            compose.runOnIdle { stage = state }
            compose.onNodeWithText(ctx.getString(label)).assertIsDisplayed()
            compose.onNodeWithText(missing).assertDoesNotExist()
        }
    }

    @Test fun compactLargeTextKeepsStopAndDirectionVisibleWithoutStealingReadingPosition() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        fun row(id: Long) = SpeechTranscript(id, pair, translation = "Translation #" + id, status = SpeechTranscriptStatus.COMPLETE)
        var snapshot by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true, transcripts = (1L..25L).map(::row)))
        var stops = 0
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                MaterialTheme { Box(Modifier.width(360.dp).height(290.dp)) {
                    ListeningScreen(pair, snapshot, false, false, true, {}, { stops++ }) {}
                } }
            }
        }
        compose.onNodeWithText("Translation #25").assertIsDisplayed()
        compose.onNodeWithTag("listening_microphone").assertTextContains(ctx.getString(R.string.listening_microphone)).assertIsDisplayed()
        for ((tag, label, lang) in listOf(Triple("listening_source", R.string.listening_source, pair.source), Triple("listening_target", R.string.listening_target, pair.target))) {
            val expectedName = ctx.getString(requireNotNull(io.github.ngoroth.offlinetranslator.ui.languageNameResource(lang)))
            compose.onNodeWithTag(tag).assertIsDisplayed().assertTextContains(ctx.getString(label), substring = true)
                .assertTextContains(expectedName, substring = true).assert(!hasClickAction())
        }
        compose.onNodeWithTag("conversation_speech_output").assertDoesNotExist()
        compose.onNodeWithTag("listening_feed").performTouchInput { swipeDown() }
        compose.onNodeWithTag("listening_latest").assertIsDisplayed()
        val reading = compose.onAllNodes(hasAnyAncestor(hasTestTag("listening_feed")) and hasText("Translation #", substring = true)).fetchSemanticsNodes()
            .first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        val before = compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { snapshot = snapshot.copy(transcripts = snapshot.transcripts + row(26)) }
        assertEquals(before, compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithTag("listening_latest").performClick()
        compose.onNodeWithText("Translation #26").assertIsDisplayed()
        compose.onNodeWithTag("listening_action").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun matchingPrefixIsShownOnlyWhenTheInitialPreviewDoesNotFit() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val epoch = MutableStateFlow(0L)
        val short = "Turn right"
        val full = "$short at the station."
        val long = full.repeat(30)
        var preview by mutableStateOf(ListeningDraft(full, 0, 40960, 0))
        compose.setContent {
            MaterialTheme { Box(Modifier.width(320.dp).height(360.dp)) {
                ListeningScreen(pair, SpeechPipelineState(sessionActive = true, captureActive = true, listeningDraft = preview),
                    false, false, true, {}, {}, listeningDraftEpoch = epoch) {}
            } }
        }
        val draft = compose.onNodeWithTag("listening_draft")
        draft.assertIsDisplayed().assertTextContains(full)
        compose.runOnIdle { preview = preview.copy(repeatedPrefix = short) }
        draft.assertIsDisplayed().assertTextContains(full)
        compose.runOnIdle { preview = preview.copy(translation = long, repeatedPrefix = null) }
        draft.assertDoesNotExist()
        compose.runOnIdle { preview = preview.copy(repeatedPrefix = short) }
        draft.assertIsDisplayed().assertTextContains(short)
        compose.onNodeWithText(long).assertDoesNotExist()
        compose.runOnIdle { epoch.value++ }
        draft.assertDoesNotExist()
    }

    @Test fun compactLargeDraftReplacesTextWithoutStealingReadingPositionAndStopClearsIt() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val rows = (1L..25L).map {
            SpeechTranscript(it, pair, translation = "Finished #$it", status = SpeechTranscriptStatus.COMPLETE)
        }
        var snapshot by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true, transcripts = rows))
        val first = ListeningDraft("First provisional translation", 0, 32_256, 0)
        val replacement = ListeningDraft("Replacement with a visible marker.", 0, 64_512, 0)
        val epoch = kotlinx.coroutines.flow.MutableStateFlow(0L)
        var mount by mutableIntStateOf(0)
        val label = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.listening_draft)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                MaterialTheme { Box(Modifier.width(320.dp).height(360.dp)) {
                    key(mount) {
                        ListeningScreen(pair, snapshot, false, false, true, {}, {
                            snapshot = snapshot.copy(captureActive = false)
                        }, listeningDraftEpoch = epoch) {}
                    }
                } }
            }
        }
        val draft = compose.onNodeWithTag("listening_draft")
        val feed = compose.onNodeWithTag("listening_feed")
        val stop = compose.onNodeWithTag("listening_action")
        draft.assertDoesNotExist()
        compose.runOnIdle { snapshot = snapshot.copy(listeningDraft = first) }
        draft.assertIsDisplayed().assertTextContains(label).assertTextContains(checkNotNull(first.translation))
        assertFalse(draft.fetchSemanticsNode().config.contains(SemanticsProperties.LiveRegion))
        assertTrue(feed.fetchSemanticsNode().boundsInRoot.contains(draft.fetchSemanticsNode().boundsInRoot.center))
        assertTrue(draft.fetchSemanticsNode().boundsInRoot.bottom <= stop.fetchSemanticsNode().boundsInRoot.top)
        feed.performTouchInput { swipeDown() }
        compose.onNodeWithTag("listening_latest").assertIsDisplayed()
        val reading = compose.onAllNodes(hasAnyAncestor(hasTestTag("listening_feed")) and hasText("Finished #", substring = true))
            .fetchSemanticsNodes().first { !it.boundsInRoot.isEmpty }
        val tag = reading.config[SemanticsProperties.TestTag]
        val before = reading.boundsInRoot.top
        compose.runOnIdle { snapshot = snapshot.copy(listeningDraft = replacement) }
        assertEquals(before, compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top, 1f)
        stop.assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { epoch.value++ }
        draft.assertDoesNotExist()
        compose.onNodeWithTag("listening_latest").performClick()
        compose.runOnIdle { snapshot = snapshot.copy(listeningDraft = replacement.copy(leaseEpoch = epoch.value)) }
        draft.assertTextContains(checkNotNull(replacement.translation))
        val liveState = compose.runOnIdle { snapshot }
        stop.performClick()
        draft.assertDoesNotExist()
        compose.runOnIdle {
            snapshot = liveState.retainedListeningHistory()
            mount++
        }
        draft.assertDoesNotExist()
        compose.onNodeWithTag("listening_row_25").assertIsDisplayed()
    }

    @Test fun compactFeedGrowsAndPromotesSameItemWithoutShowingOversizeOrChangedFact() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val epoch = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val id = 73L
        val original = "Подождите 27 минут."
        val reworded = "Ждите 27 минут."
        val expanded = "$reworded Затем идите к красной двери. Cafe\u0301 𐐀"
        fun draft(text: String) = ListeningDraft(text, 0, 60_000, 0, id)
        var state by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true,
            listeningDraft = draft("Подождите 26 минут.")))
        compose.setContent { MaterialTheme { Box(Modifier.width(320.dp).height(640.dp)) {
            ListeningScreen(pair, state, false, false, true, {}, {}, listeningDraftEpoch = epoch) {}
        } } }
        val draftNode = compose.onNodeWithTag("listening_draft")
        draftNode.assertIsDisplayed().assertTextContains("Подождите 26 минут.")
        compose.runOnIdle { state = state.copy(listeningDraft = null) }
        draftNode.assertDoesNotExist()
        compose.runOnIdle { state = state.copy(listeningDraft = draft(original)) }
        draftNode.assertIsDisplayed().assertTextContains(original)
        compose.runOnIdle { state = state.copy(listeningDraft = draft(reworded)) }
        draftNode.assertIsDisplayed().assertTextContains(reworded)
        compose.runOnIdle { state = state.copy(listeningDraft = draft(expanded)) }
        draftNode.assertIsDisplayed().assertTextContains(expanded)
        compose.runOnIdle { state = state.copy(listeningDraft = draft(expanded.repeat(100))) }
        draftNode.assertIsDisplayed()
        compose.onNodeWithText(expanded.repeat(100)).assertDoesNotExist()
        compose.onNodeWithText(expanded).assertDoesNotExist()
        compose.onNodeWithTag("listening_action").assertIsDisplayed()
        compose.runOnIdle { state = state.copy(listeningDraft = draft(expanded)) }
        draftNode.assertIsDisplayed()
        compose.runOnIdle {
            state = state.copy(captureActive = false, listeningDraft = null,
                transcripts = listOf(SpeechTranscript(id, pair, translation = expanded, status = SpeechTranscriptStatus.COMPLETE)))
        }
        draftNode.assertDoesNotExist()
        compose.onNodeWithTag("listening_row_$id").assertIsDisplayed().assertTextContains(expanded)
        compose.onNodeWithText("Подождите 26 минут.").assertDoesNotExist()
    }
}
