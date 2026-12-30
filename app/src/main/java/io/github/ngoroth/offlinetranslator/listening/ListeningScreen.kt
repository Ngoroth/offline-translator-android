package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.ui.mainActionColors
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.ui.CaptureStatus
import io.github.ngoroth.offlinetranslator.ui.captureIndicator
import io.github.ngoroth.offlinetranslator.ui.LanguagePairControls
import io.github.ngoroth.offlinetranslator.ui.languageName
import io.github.ngoroth.offlinetranslator.ui.ProviderAttribution
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun ListeningPreparation(checked: Boolean, speechReady: Boolean, installing: Boolean, recognition: SpeechRecognitionReadiness?,
    translation: TranslationPreparationState?, packages: List<SpeechModelStatus>) {
    val transfer = if (installing) packages.firstOrNull { it.state == SpeechModelInstallState.DOWNLOADING || it.state == SpeechModelInstallState.VERIFYING } else null
    if (transfer != null) {
        val verifying = transfer.state == SpeechModelInstallState.VERIFYING
        io.github.ngoroth.offlinetranslator.ui.PreparationProgress(stringResource(if (verifying) R.string.speech_verifying else R.string.speech_downloading),
            downloadedBytes = if (verifying) null else transfer.downloadedBytes.toDouble(),
            totalBytes = if (verifying) null else transfer.sizeBytes.toDouble())
    } else if (!checked && translation?.phase in listOf(null, TranslationPreparationPhase.MISSING, TranslationPreparationPhase.READY)) {
        Text(stringResource(R.string.conversation_checking))
    } else {
        if (checked && !speechReady && recognition == SpeechRecognitionReadiness.READY) {
            Text(stringResource(R.string.model_vad_silero) + ": " + stringResource(R.string.model_prepare_hint))
        }
        if (translation != null && translation.phase != TranslationPreparationPhase.READY) io.github.ngoroth.offlinetranslator.ui.TranslationPreparation(translation)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ListeningScreen(pair: LanguagePair, state: SpeechPipelineState, ready: Boolean, editable: Boolean,
    canStop: Boolean, onPair: (LanguagePair) -> Unit, onAction: () -> Unit, provider: TranslationProviderDescriptor? = null,
    listeningDraftEpoch: StateFlow<Long>? = null,
    details: @Composable () -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    val rows = remember(state.transcripts) { state.transcripts.filter { it.status == SpeechTranscriptStatus.COMPLETE || it.status == SpeechTranscriptStatus.ERROR } }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollBackward }.collect { (scrolling, away) ->
            if (scrolling || !away) follow = !away
        }
    }
    val epoch = listeningDraftEpoch?.collectAsState()?.value
    val draft = state.visibleListeningDraft(epoch)
    var liveItem by remember(epoch) { mutableStateOf<Long?>(null) }
    SideEffect { if (draft?.itemId != null) liveItem = draft.itemId }
    val draftKey = draft?.let { it.itemId ?: "draft" }
    val latest = draftKey ?: rows.lastOrNull()?.id
    LaunchedEffect(latest) { if (follow && latest != null) list.scrollToItem(0) }
    val observer = LocalListeningRenderObserver.current
    if (observer != null) {
        val density = LocalDensity.current
        SideEffect { observer.onStateApplied(state, density.fontScale, density.density) }
    }
    val indicator = captureIndicator(when {
        !state.sessionActive -> R.string.conversation_capture_off
        state.captureActive -> R.string.listening_microphone
        else -> R.string.conversation_capture_wait
    })
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.background(indicator.backdrop)
        .observeViewport(observer, "screen"), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.sessionActive) Row(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.listening_source) + ": " + languageName(pair.source),
                Modifier.weight(1f).testTag("listening_source"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.listening_target) + ": " + languageName(pair.target),
                Modifier.weight(1f).testTag("listening_target"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BoxWithConstraints(Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
        val label = stringResource(R.string.listening_draft)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val labelWidth = with(density) { (maxWidth.roundToPx() - 2 * ListeningCardInset.roundToPx()).coerceAtLeast(0) }
        val measureWidth = (labelWidth - with(density) { 2 * ListeningTextInset.roundToPx() }).coerceAtLeast(0)
        val feedTop = if (state.sessionActive) 4.dp else 20.dp
        val measureHeight = with(density) { (maxHeight - feedTop - 32.dp).roundToPx() }
        val bodyStyle = LocalTextStyle.current
        val labelStyle = MaterialTheme.typography.labelMedium
        val promoted = rows.lastOrNull()?.takeIf { it.id == liveItem && draft == null }
        val labelHeight = remember(label, labelWidth, labelStyle, measurer) {
            measurer.measure(label, labelStyle, constraints = Constraints(maxWidth = labelWidth)).size.height
        }
        val translation = draft?.translation
        val repeated = draft?.repeatedPrefix
        val (liveText, bodyHeight) = remember(translation, repeated, measureWidth, measureHeight, labelHeight, bodyStyle, measurer) {
            val constraints = Constraints(maxWidth = measureWidth)
            val height = translation?.let { measurer.measure(it, bodyStyle, constraints = constraints).size.height } ?: 0
            if (height + labelHeight > measureHeight && repeated != null) {
                repeated to measurer.measure(repeated, bodyStyle, constraints = constraints).size.height
            } else translation to height
        }
        val legacyDraft = draft != null && draft.itemId == null
        val fits = liveText != null && bodyHeight + labelHeight <= measureHeight
        var reservedBodyHeight by remember(draft?.itemId ?: promoted?.id, measureWidth, measureHeight, bodyStyle, measurer) {
            mutableIntStateOf(0)
        }
        if (fits && !legacyDraft && bodyHeight > reservedBodyHeight) SideEffect { reservedBodyHeight = bodyHeight }
        val reservedHeight = with(LocalDensity.current) { reservedBodyHeight.toDp() }
        val labelSpace = with(LocalDensity.current) { labelHeight.toDp() }
        LazyColumn(state = list, reverseLayout = true, modifier = Modifier.fillMaxSize()
            .testTag("listening_feed").observeViewport(observer, "feed"),
            contentPadding = PaddingValues(top = feedTop, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top)) {
            if (draft != null) item(key = checkNotNull(draftKey)) {
                if (fits || !legacyDraft) {
                    Box(Modifier.testTag("listening_draft_${draft.itemId ?: "initial"}")) {
                        Column(Modifier.fillMaxWidth().testTag("listening_draft")
                            .semantics(mergeDescendants = true) {}.observeViewport(observer, "draft")
                            .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium)
                            .padding(horizontal = ListeningCardInset, vertical = 8.dp)) {
                            Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            val body = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            when {
                                fits -> Box(body.heightIn(min = reservedHeight), contentAlignment = Alignment.TopStart) {
                                    ListeningRenderedText(checkNotNull(liveText), "listening_draft", Modifier.fillMaxWidth(), observer,
                                        MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                liveText == null && draft.translationPending -> Box(body.height(reservedHeight), propagateMinConstraints = false) {
                                    Text(stringResource(R.string.listening_clarifying), overflow = TextOverflow.Clip,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                else -> Spacer(body.height(reservedHeight))
                            }
                        }
                    }
                }
            }
            items(rows.size, key = { rows[rows.lastIndex - it].id }) { i ->
                val row = rows[rows.lastIndex - i]
                val tag = "listening_row_${row.id}"
                val container = when {
                    row.status == SpeechTranscriptStatus.ERROR -> MaterialTheme.colorScheme.errorContainer
                    draft == null && i == 0 -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                }
                Column(Modifier.fillMaxWidth().testTag(tag).semantics(mergeDescendants = true) {}
                    .background(container, MaterialTheme.shapes.medium)
                    .padding(horizontal = ListeningCardInset, vertical = 8.dp)) {
                    if (row.id == promoted?.id && reservedBodyHeight > 0) Spacer(Modifier.height(labelSpace))
                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .heightIn(min = if (row.id == promoted?.id) reservedHeight else 0.dp)) {
                        ListeningRenderedText(row.translation ?: stringResource(R.string.listening_gap), tag,
                            Modifier.fillMaxWidth(), observer, contentColorFor(container))
                    }
                }
            }
            if (rows.isEmpty() && draft == null && (ready || state.sessionActive)) item(key = "empty") {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = (maxHeight - 180.dp).coerceIn(0.dp, 320.dp))
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(painterResource(R.drawable.conversation_microphone), contentDescription = null,
                        modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.mode_listening), style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center)
                    Text(stringResource(R.string.conversation_empty_result), style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!state.sessionActive) item(key = "controls") {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    LanguagePairControls(pair, editable, stringResource(R.string.listening_source), stringResource(R.string.listening_target),
                        "listening_source", "listening_target", "listening_swap", onPair)
                    details()
                }
            }
        }
        }
        if (!follow && (rows.isNotEmpty() || draft != null)) TextButton(onClick = { follow = true; scope.launch { list.scrollToItem(0) } },
            modifier = Modifier.testTag("listening_latest")) { Text(stringResource(R.string.listening_latest)) }
        Surface(Modifier.fillMaxWidth(), color = indicator.panel, contentColor = MaterialTheme.colorScheme.onSurface) {
            BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                val compact = maxHeight < 480.dp
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (state.droppedSegments > 0) Text(stringResource(R.string.listening_gap),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center)
                    val status: @Composable (Modifier) -> Unit = { modifier ->
                        CaptureStatus(indicator,
                            modifier.testTag("listening_microphone").semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                            textStyle = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleLarge)
                    }
                    val action: @Composable (Modifier) -> Unit = { modifier ->
                        Button(onClick = onAction, enabled = if (state.sessionActive) canStop else ready,
                            colors = mainActionColors(),
                            modifier = modifier.heightIn(min = if (compact) 48.dp else 56.dp)
                                .testTag("listening_action")) {
                            Text(stringResource(if (state.sessionActive) R.string.listening_stop else R.string.conversation_start_short),
                                textAlign = TextAlign.Center)
                        }
                    }
                    if (compact) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            status(Modifier.weight(1f))
                            action(Modifier.widthIn(max = 112.dp))
                        }
                    } else {
                        status(Modifier)
                        action(Modifier.widthIn(max = 244.dp).fillMaxWidth())
                    }
                    CompositionLocalProvider(
                        LocalTextStyle provides MaterialTheme.typography.bodySmall,
                        LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                    ) { ProviderAttribution(provider) }
                }
            }
        }
    }
}

internal fun SpeechPipelineState.visibleListeningDraft(epoch: Long?): ListeningDraft? =
    listeningDraft?.takeIf { it.leaseEpoch == epoch && sessionActive &&
        (captureActive || it.itemId != null) }

/** Opt-in render observation for the matched instrumented runs; normal screens have no observer. */
internal val LocalListeningRenderObserver = staticCompositionLocalOf<ListeningRenderObserver?> { null }

internal interface ListeningRenderObserver {
    fun onStateApplied(state: SpeechPipelineState, fontScale: Float, density: Float)
    fun onViewportPositioned(name: String, bounds: Rect)
    fun onTextDrawn(tag: String, layout: TextLayoutResult, origin: Offset, clippedBounds: Rect)
    fun onTextRemoved(tag: String)
}

private fun Modifier.observeViewport(observer: ListeningRenderObserver?, name: String): Modifier =
    if (observer == null) this else onGloballyPositioned { observer.onViewportPositioned(name, it.boundsInRoot()) }

private class TextPlacement {
    var clip: LayoutCoordinates? = null
    var coordinates: LayoutCoordinates? = null
    var layout: TextLayoutResult? = null
}

@Composable
private fun ListeningRenderedText(
    text: String,
    tag: String,
    modifier: Modifier,
    observer: ListeningRenderObserver?,
    color: androidx.compose.ui.graphics.Color,
    lines: Int? = null,
) {
    val overflow = if (lines == null) TextOverflow.Clip else TextOverflow.Ellipsis
    val inset = Modifier.fillMaxWidth().padding(horizontal = ListeningTextInset)
    val clipBounds = modifier.clipToBounds()
    if (observer == null) {
        Box(clipBounds) { Text(text, inset, color = color, overflow = overflow, maxLines = lines ?: Int.MAX_VALUE) }
        return
    }
    val placement = remember { TextPlacement() }
    DisposableEffect(observer, tag) { onDispose { observer.onTextRemoved(tag) } }
    Box(clipBounds.onPlaced { placement.clip = it }) {
        Text(text, inset.then(Modifier.onPlaced { placement.coordinates = it }.drawWithContent {
            drawContent()
            val coordinates = placement.coordinates
            val clip = placement.clip
            val layout = placement.layout
            if (coordinates != null && coordinates.isAttached && clip != null && clip.isAttached && layout != null) {
                observer.onTextDrawn(tag, layout, coordinates.localToRoot(Offset.Zero), clip.boundsInRoot())
            }
        }), color = color, overflow = overflow, maxLines = lines ?: Int.MAX_VALUE, onTextLayout = { placement.layout = it })
    }
}

private val ListeningTextInset = 2.dp
private val ListeningCardInset = 14.dp
