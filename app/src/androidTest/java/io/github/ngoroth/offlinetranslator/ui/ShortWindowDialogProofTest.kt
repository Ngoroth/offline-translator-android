package io.github.ngoroth.offlinetranslator.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Insets
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.conversation.ConversationTestTags
import io.github.ngoroth.offlinetranslator.core.AppSettings
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.settings.SettingsSheet
import io.github.ngoroth.offlinetranslator.settings.SettingsTestTags
import io.github.ngoroth.offlinetranslator.settings.SettingsUiState
import io.github.ngoroth.offlinetranslator.settings.TranslationSetupGate
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.translation.TranslationTestTags
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

class ShortWindowDialogProofTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    private val content = mutableStateOf<@Composable () -> Unit>({})
    private lateinit var proof: ProofRun

    @get:Rule
    val optIn = TestRule { test, description ->
        object : Statement() {
            override fun evaluate() {
                val selector = "${description.className}#${description.methodName}"
                assumeTrue("Select exactly $selector to run on a coordinated device",
                    InstrumentationRegistry.getArguments().getString("class") == selector)

                proof = ProofRun(selector)
                try {
                    compose.apply(test, description).evaluate()
                    proof.finish()
                } catch (failure: Throwable) {
                    try {
                        proof.fail(failure)
                    } catch (recordingFailure: Exception) {
                        failure.addSuppressed(recordingFailure)
                    }
                    throw failure
                }
            }
        }
    }

    @Test fun shortWindowDialogsKeepActionsReachable() = exercise(Mode.SHORT_LANDSCAPE)

    @Test fun portraitDialogsKeepActionsReachable() = exercise(Mode.PORTRAIT)

    private fun exercise(mode: Mode) {
        proof.mode = mode
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) { content.value() }
            }
        }
        proof.surface("text-chooser") { chooser(conversation = false) }
        proof.surface("conversation-chooser") { chooser(conversation = true) }
        proof.surface("settings") { settings() }
        proof.surface("setup") { translationSetup() }
    }

    private fun chooser(conversation: Boolean) {
        val firstTag = if (conversation) ConversationTestTags.LANGUAGE_FIRST else TranslationTestTags.LANGUAGE_FIRST
        val firstLabel = if (conversation) R.string.language_participant_first else R.string.language_source
        val initial = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val pair = mutableStateOf(initial)
        val selections = mutableListOf<LanguagePair>()
        val finalLanguage = LanguageCatalog.entries.last().id
        val last = tagged("${firstTag}_option_${finalLanguage.value}")
        val close = tagged("${firstTag}_close")
        val title = dialogNode(hasText(text(firstLabel)))
        show {
            LanguagePairControls(
                pair = pair.value, enabled = true,
                firstLabel = stringResource(firstLabel),
                secondLabel = stringResource(if (conversation) R.string.language_participant_second else R.string.language_target),
                firstTag = firstTag,
                secondTag = if (conversation) ConversationTestTags.LANGUAGE_SECOND else TranslationTestTags.LANGUAGE_SECOND,
                swapTag = if (conversation) ConversationTestTags.LANGUAGE_SWAP else TranslationTestTags.SWAP,
                onPairSelected = { pair.value = it; selections += it },
                conversationCoverage = if (conversation) setOf(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN) else null,
            )
        }

        val opener = compose.onNodeWithTag(firstTag)
        opener.assertIsDisplayed().performTouchInput { click() }
        val start = checkpoint("initial", "title" to title, "close" to close)
        start.visible("title")
        start.touchTarget("close")
        if (conversation) dialogNode(hasText(text(R.string.language_conversation_coverage_explanation))).assertIsDisplayed()

        val scroll = dialogNode(hasScrollAction())
        val initialOffset = scrollOffset(scroll)
        scroll.performTouchInput { swipeUp() }
        val swipedOffset = scrollOffset(scroll)
        proof.observe("touchScrollOffsetPx", JSONArray(listOf(initialOffset, swipedOffset)))
        assertTrue("A swipe must move the chooser body", swipedOffset > initialOffset)
        last.performScrollTo()
        val end = checkpoint("last-option", "title" to title, "close" to close, "finalOption" to last)
        start.assertUnmoved(end, "title", "close")
        end.visible("title")
        end.touchTarget("close")
        end.touchTarget("finalOption")
        close.performTouchInput { click() }
        compose.onNode(isDialog(), useUnmergedTree = true).assertDoesNotExist()
        val afterClose = compose.runOnIdle { pair.value to selections.toList() }
        proof.observe("dismissal", JSONObject().put("pair", afterClose.first.asJson())
            .put("selections", JSONArray(afterClose.second.map { it.asJson() })))
        assertEquals(initial to emptyList<LanguagePair>(), afterClose)

        opener.performTouchInput { click() }
        tagged("${firstTag}_option_${initial.source.value}").assertIsSelected()
        last.performScrollTo().performTouchInput { click() }
        val expected = initial.copy(source = finalLanguage)
        val afterSelection = compose.runOnIdle { pair.value to selections.toList() }
        proof.observe("selection", JSONObject().put("pair", afterSelection.first.asJson())
            .put("selections", JSONArray(afterSelection.second.map { it.asJson() })))
        assertEquals(expected to listOf(expected), afterSelection)
        compose.onNode(isDialog(), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun settings() {
        val providers = listOf(MozillaTranslationEngine.descriptor, TencentTranslationEngine.descriptor)
        val draft = AppSettings(translationEngineId = providers.first().id, translationSetupComplete = true)
        val state = mutableStateOf(SettingsUiState(draft = draft, loading = false, editable = true))
        val open = mutableStateOf(true)
        val applied = mutableListOf<AppSettings>()
        var closed = 0
        val body = tagged(SettingsTestTags.BODY)
        val apply = tagged(SettingsTestTags.APPLY)
        val close = tagged(SettingsTestTags.CLOSE)
        val advanced = tagged(SettingsTestTags.ADVANCED)
        val silence = tagged(SettingsTestTags.SILENCE)
        show {
            if (open.value) SettingsSheet(state.value, providers,
                onDraftChanged = { state.value = state.value.copy(draft = it) },
                onApply = { applied += state.value.draft }, onReset = {}, onRetry = {},
                onClose = { closed++; open.value = false },
            )
        }
        val start = checkpoint("initial", "apply" to apply, "close" to close)
        start.touchTarget("apply")
        start.touchTarget("close")
        silence.assertDoesNotExist()
        val initialOffset = scrollOffset(body)
        advanced.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        silence.performScrollTo()
        val end = checkpoint("advanced", "apply" to apply, "close" to close, "silence" to silence)
        val endOffset = scrollOffset(body)
        proof.observe("bodyScrollOffsetPx", JSONArray(listOf(initialOffset, endOffset)))
        assertTrue("The Settings body must scroll to advanced choices", endOffset > initialOffset)
        start.assertUnmoved(end, "apply", "close")
        end.touchTarget("silence")
        end.touchTarget("apply")
        end.touchTarget("close")
        apply.performTouchInput { click() }
        val appliedDrafts = compose.runOnIdle { applied.toList() }
        proof.observe("apply", JSONObject().put("count", appliedDrafts.size)
            .put("engineIds", JSONArray(appliedDrafts.map { it.translationEngineId })))
        assertEquals(listOf(draft), appliedDrafts)
        close.performTouchInput { click() }
        val closeCount = compose.runOnIdle { closed }
        proof.observe("closeCount", closeCount)
        assertEquals(1, closeCount)
        compose.onNode(isDialog(), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun translationSetup() {
        val providers = listOf(MozillaTranslationEngine.descriptor, TencentTranslationEngine.descriptor)
        val state = mutableStateOf(SettingsUiState(loading = false, editable = true))
        val attempted = mutableListOf<String>()
        var loadRetries = 0
        val first = tagged("${SettingsTestTags.TRANSLATION_ENGINE}_option_${providers.first().id}")
        val second = tagged("${SettingsTestTags.TRANSLATION_ENGINE}_option_${providers.last().id}")
        val retry = tagged(SettingsTestTags.RETRY)
        val saveError = dialogNode(hasText(text(R.string.settings_save_error)))
        show {
            TranslationSetupGate(state.value, providers, onComplete = {
                attempted += it
                state.value = state.value.copy(saveError = true)
            }, onRetry = { loadRetries++ }) {}
        }
        checkpoint("initial")
        first.performScrollTo()
        checkpoint("first-provider", "provider" to first).touchTarget("provider")
        first.performTouchInput { click() }
        val firstId = providers.first().id
        val secondId = providers.last().id
        assertSetupAttempts(attempted, listOf(firstId))
        saveError.performScrollTo()
        val error = checkpoint("save-error", "error" to saveError, "retry" to retry)
        error.visible("error")
        error.touchTarget("retry")
        val body = dialogNode(hasScrollAction())
        val axis = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val (offset, maximum) = compose.runOnIdle { axis.value() to axis.maxValue() }
        proof.observe("saveErrorBodyMaxOffsetPx", maximum.toDouble())
        if (maximum > 0f) {
            val delta = if (offset < maximum / 2f) maximum - offset else -offset
            body.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, delta) }
            val moved = checkpoint("save-error-scrolled", "retry" to retry)
            val movedOffset = scrollOffset(body)
            proof.observe("saveErrorBodyOffsetsPx", JSONArray(listOf(offset, movedOffset)))
            assertTrue("Setup body must move before comparing Retry bounds", movedOffset != offset)
            moved.touchTarget("retry")
            error.assertUnmoved(moved, "retry")
        } else {
            proof.observe("saveErrorBody", "no-overflow")
            assertEquals("Only ordinary portrait may omit the overflow comparison", Mode.PORTRAIT, proof.mode)
        }

        second.performScrollTo()
        val end = checkpoint("second-provider", "provider" to second, "retry" to retry)
        end.touchTarget("provider")
        end.touchTarget("retry")
        second.performTouchInput { click() }
        assertSetupAttempts(attempted, listOf(firstId, secondId))
        checkpoint("retry", "retry" to retry).touchTarget("retry")
        retry.performTouchInput { click() }
        assertSetupAttempts(attempted, listOf(firstId, secondId, secondId))
        val loadRetryCount = compose.runOnIdle { loadRetries }
        proof.observe("loadRetryCount", loadRetryCount)
        assertEquals("Save Retry must call onComplete with the selected provider", 0, loadRetryCount)
    }

    private fun assertSetupAttempts(attempted: List<String>, expected: List<String>) {
        val actual = compose.runOnIdle { attempted.toList() }
        proof.observe("saveAttempts", JSONArray(actual))
        assertEquals(expected, actual)
    }

    private fun show(surface: @Composable () -> Unit) {
        compose.runOnIdle { content.value = surface }
    }

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun dialogNode(matcher: SemanticsMatcher): SemanticsNodeInteraction =
        compose.onNode(matcher and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun tagged(tag: String): SemanticsNodeInteraction = dialogNode(hasTestTag(tag))

    private fun scrollOffset(node: SemanticsNodeInteraction): Float {
        val axis = node.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return compose.runOnIdle { axis.value() }
    }

    private fun dialogFocus(view: View, decor: View): Pair<Boolean, String> {
        val token = view.windowToken
        val windows = WindowInspector.getGlobalWindowViews()
        val focused = token != null && windows.singleOrNull {
            it.windowToken == token && it.hasWindowFocus()
        } === decor
        val diagnostics = windows.joinToString(prefix = "rootAttached=${view.isAttachedToWindow}, tokenPresent=${token != null}, windows=[", postfix = "]") {
            "${it.javaClass.simpleName}(decor=${it === decor}, tokenMatch=${token != null && it.windowToken == token}, attached=${it.isAttachedToWindow}, focused=${it.hasWindowFocus()})"
        }
        return focused to diagnostics
    }

    private fun checkpoint(name: String, vararg controls: Pair<String, SemanticsNodeInteraction>): Checkpoint {
        val dialog = compose.onNode(isDialog(), useUnmergedTree = true)
        val root = dialog.fetchSemanticsNode("Expected exactly one Compose dialog at $name")
        val owner = requireNotNull(root.root as? ViewRootForTest) { "Dialog has no Android Compose root" }
        val host = compose.activity
        val view = owner.view
        val decor = compose.runOnIdle {
            generateSequence(view) { it.parent as? View }
                .filterIsInstance<DialogWindowProvider>().first().window.decorView
        }
        var focusState = ""
        try {
            compose.waitUntil(
                conditionDescription = "focused dialog decor at $name",
                timeoutMillis = 5_000,
            ) {
                compose.runOnUiThread {
                    val (focused, diagnostics) = dialogFocus(view, decor)
                    focusState = diagnostics
                    focused
                }
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("No unique focused dialog decor at $name: $focusState", timeout)
        }
        val measuredRoot = dialog.fetchSemanticsNode("Expected exactly one Compose dialog at $name")
        check(measuredRoot.root === owner) { "Dialog root changed while waiting for focus at $name" }
        val window = compose.runOnIdle {
            check(generateSequence(view) { it.parent as? View }
                .filterIsInstance<DialogWindowProvider>().first().window.decorView === decor) {
                "Dialog decor changed while waiting for focus at $name"
            }
            val token = requireNotNull(view.windowToken) { "Dialog root is detached" }
            check(view.findViewTreeLifecycleOwner() === host && token != host.window.decorView.windowToken) {
                "Compose dialog root does not belong to the test host's separate dialog window"
            }
            val (focused, diagnostics) = dialogFocus(view, decor)
            check(focused) { "Dialog lost unique focus before measurement at $name: $diagnostics; ready=$focusState" }

            val insets = requireNotNull(decor.rootWindowInsets) { "Dialog has no dispatched window insets" }
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val windowOrigin = IntArray(2).also(decor::getLocationInWindow)
            val screenOrigin = IntArray(2).also(decor::getLocationOnScreen)
            val hostBounds = host.windowManager.currentWindowMetrics.bounds
            val decorBounds = Rect(windowOrigin[0].toFloat(), windowOrigin[1].toFloat(),
                (windowOrigin[0] + decor.width).toFloat(), (windowOrigin[1] + decor.height).toFloat())
            val safe = Insets.max(bars, Insets.max(cutout, ime))
            val usable = Rect(decorBounds.left + safe.left, decorBounds.top + safe.top,
                decorBounds.right - safe.right, decorBounds.bottom - safe.bottom)
            val bounds = measuredRoot.boundsInWindow
            val density = owner.density.density
            val fontScale = owner.density.fontScale
            val orientation = decor.resources.configuration.orientation
            val metrics = JSONObject().put("decorBoundsPx", decorBounds.asJson())
                .put("decorOriginOnScreenPx", JSONArray(screenOrigin.toList()))
                .put("composeDialogBoundsPx", bounds.asJson()).put("usableBoundsPx", usable.asJson())
                .put("systemBarsPx", bars.asJson()).put("displayCutoutPx", cutout.asJson()).put("imePx", ime.asJson())
                .put("hostBoundsOnScreenPx", JSONArray(listOf(hostBounds.left, hostBounds.top, hostBounds.right, hostBounds.bottom)))
                .put("orientation", orientation).put("density", density.toDouble()).put("fontScale", fontScale.toDouble())
                .put("usableHeightDp", (usable.height / density).toDouble())
            DialogWindow(metrics, usable, density, fontScale, orientation, hostBounds.width(), hostBounds.height(), bounds)
        }
        val evidence = proof.checkpoint(name, window.metrics)
        dialog.assertIsDisplayed()
        val bitmap = dialog.captureToImage().asAndroidBitmap()
        try {
            proof.image(evidence, name, bitmap)
        } finally {
            bitmap.recycle()
        }
        proof.mode.assertGeometry(window)

        val rectangles = controls.associate { (label, control) ->
            val node = control.fetchSemanticsNode("Missing dialog control $label at $name")
            val rectangles = compose.runOnIdle {
                check(node.root === owner) { "$label is not in the measured dialog window" }
                val position = node.positionInWindow
                Control(Rect(position.x, position.y, position.x + node.size.width, position.y + node.size.height),
                    node.boundsInWindow, node.config.contains(SemanticsProperties.Disabled))
            }
            proof.control(evidence, label, rectangles)
            label to rectangles
        }
        return Checkpoint(window, rectangles)
    }

    private data class DialogWindow(
        val metrics: JSONObject, val usable: Rect, val density: Float, val fontScale: Float,
        val orientation: Int, val hostWidth: Int, val hostHeight: Int, val dialog: Rect,
    )

    private enum class Mode(val fontScale: Float) {
        SHORT_LANDSCAPE(2f), PORTRAIT(1f);

        fun assertGeometry(window: DialogWindow) {
            assertTrue("Empty dialog or usable bounds: ${window.metrics}", !window.usable.isEmpty && !window.dialog.isEmpty)
            assertEquals("Wrong effective dialog font scale", fontScale, window.fontScale, 0.01f)
            if (this == SHORT_LANDSCAPE) {
                assertEquals(Configuration.ORIENTATION_LANDSCAPE, window.orientation)
                assertTrue("Expected a genuinely landscape host: ${window.metrics}", window.hostWidth > window.hostHeight)
                assertTrue("Usable dialog height exceeds 400dp: ${window.metrics}", window.usable.height / window.density <= 400f)
            } else {
                assertEquals(Configuration.ORIENTATION_PORTRAIT, window.orientation)
                assertTrue("Expected a genuinely portrait host: ${window.metrics}", window.hostHeight > window.hostWidth)
            }
        }
    }

    private data class Control(val layout: Rect, val clipped: Rect, val disabled: Boolean)

    private class Checkpoint(private val window: DialogWindow, private val controls: Map<String, Control>) {
        fun visible(label: String) {
            val (layout, clipped) = controls.getValue(label)
            assertTrue("$label is empty or clipped: $layout vs $clipped", !layout.isEmpty && clipped.containsBounds(layout))
            assertTrue("$label is outside the usable dialog: $layout vs ${window.usable}", window.usable.containsBounds(layout))
        }

        fun touchTarget(label: String) {
            visible(label)
            val (layout, _, disabled) = controls.getValue(label)
            val minimum = (48 * window.density).roundToInt()
            assertTrue("$label is disabled or smaller than 48dp: $layout",
                !disabled && layout.width >= minimum && layout.height >= minimum)
        }

        fun assertUnmoved(after: Checkpoint, vararg labels: String) {
            for (label in labels) {
                assertEquals("$label moved when the dialog body scrolled",
                    controls.getValue(label).layout, after.controls.getValue(label).layout)
            }
        }
    }

    private class ProofRun(selector: String) {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val runId = UUID.randomUUID().toString()
        private val relativePath = "short-window-proof/$runId"
        private val directory = File(instrumentation.targetContext.filesDir, relativePath)
        private val manifest = File(directory, "manifest.json")
        private val expected = listOf("text-chooser", "conversation-chooser", "settings", "setup")
        private val completed = mutableListOf<String>()
        private val surfaces = JSONObject()
        private val document = JSONObject().put("runId", runId).put("selector", selector)
            .put("status", "started").put("expectedSurfaces", JSONArray(expected)).put("surfaces", surfaces)
        private lateinit var surfaceName: String
        private lateinit var commands: JSONObject
        private lateinit var checkpoints: JSONArray
        lateinit var mode: Mode

        init {
            check(directory.mkdirs()) { "Cannot create fresh proof directory: $directory" }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("short_window_proof_run_id", runId)
                putString("short_window_proof_directory", relativePath)
                putString("short_window_proof_manifest", "$relativePath/${manifest.name}")
            })
            flush()
        }

        fun surface(name: String, exercise: () -> Unit) {
            surfaceName = name
            commands = JSONObject()
            checkpoints = JSONArray()
            val entry = JSONObject().put("status", "started").put("checkpoints", checkpoints)
                .put("interactions", commands)
            surfaces.put(name, entry)
            document.put("activeSurface", name).put("mode", mode.name)
            flush()
            exercise()
            completed += name
            entry.put("status", "passed")
            flush()
        }

        fun checkpoint(name: String, metrics: JSONObject): JSONObject = JSONObject()
            .put("name", name).put("metrics", metrics).put("controls", JSONObject())
            .also { checkpoints.put(it); flush() }

        fun image(evidence: JSONObject, name: String, bitmap: Bitmap) {
            val file = File(directory, "$surfaceName-$name.png")
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Cannot save $file" } }
            evidence.put("image", file.name).put("imageWidthPx", bitmap.width).put("imageHeightPx", bitmap.height)
            flush()
        }

        fun control(evidence: JSONObject, label: String, control: Control) {
            evidence.getJSONObject("controls").put(label, JSONObject().put("layoutBoundsPx", control.layout.asJson())
                .put("clippedBoundsPx", control.clipped.asJson()).put("disabled", control.disabled))
            flush()
        }

        fun observe(name: String, value: Any) {
            commands.put(name, value)
            flush()
        }

        fun finish() {
            check(completed == expected) { "Surface proof incomplete: $completed" }
            document.remove("activeSurface")
            document.put("status", "complete")
            flush()
        }

        fun fail(failure: Throwable) {
            if (::surfaceName.isInitialized && surfaceName !in completed) surfaces.getJSONObject(surfaceName).put("status", "failed")
            document.put("status", "failed").put("failure", failure.stackTraceToString())
            flush()
        }

        private fun flush() = manifest.writeText(document.toString(2) + "\n")
    }
}

private fun Rect.containsBounds(other: Rect): Boolean =
    other.left >= left - 1 && other.top >= top - 1 && other.right <= right + 1 && other.bottom <= bottom + 1

private fun Rect.asJson() = JSONArray(listOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()))

private fun Insets.asJson() = JSONArray(listOf(left, top, right, bottom))

private fun LanguagePair.asJson() = JSONArray(listOf(source.value, target.value))
