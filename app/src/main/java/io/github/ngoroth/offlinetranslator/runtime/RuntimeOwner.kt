package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.sherpa.NativeConversationRecognitionEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap

interface RuntimeOwner {
    val isBusy: Boolean
    val activity: StateFlow<Boolean>
    fun interrupt()
    /** Release faults are values until the consumer boundary, preserving their actual identity. */
    suspend fun closeAndJoin(): Result<Unit>
}

/** Settings writes, starts, and replacements share one gate; actual lease teardown precedes construction. */
class RuntimeOwnerController(private val scope: CoroutineScope) {
    private val control = Mutex()
    @Volatile private var current: RuntimeOwner? = null
    @Volatile private var exclusive = false
    private var observation: Job? = null
    private val mutableBusy = MutableStateFlow(false)
    private val mutableArtifactUpdateReserved = MutableStateFlow(false)
    internal val artifactUpdateReserved = mutableArtifactUpdateReserved.asStateFlow()
    @Volatile private var artifactUpdateJob: Job? = null
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()
    private val mutableTeardownFailed = MutableStateFlow(false)
    val teardownFailed: StateFlow<Boolean> = mutableTeardownFailed.asStateFlow()
    private val mutableOwnershipVersion = MutableStateFlow(0L)
    val ownershipVersion: StateFlow<Long> = mutableOwnershipVersion.asStateFlow()
    private var teardownFailure: Throwable? = null

    fun isCurrent(owner: RuntimeOwner): Boolean = current === owner && !mutableTeardownFailed.value

    suspend fun <T : RuntimeOwner> replace(build: suspend () -> T): T {
        cancelArtifactUpdate()
        return checkNotNull(admit(replaceCurrent = true, isFresh = { true }, build = build))
    }

    /** An initial mount may replace only the predecessor it observed. Later opens never steal. */
    internal suspend fun <T : RuntimeOwner> open(
        initialVersion: Long?, isFresh: () -> Boolean, build: suspend () -> T,
    ): T? = if (initialVersion == null) createIfUnowned({ isFresh() }, build)
    else admit(replaceCurrent = true, initialVersion = initialVersion, isFresh = { isFresh() }, build = build)

    private suspend fun <T : RuntimeOwner> admit(
        replaceCurrent: Boolean, initialVersion: Long? = null, isFresh: suspend () -> Boolean, build: suspend () -> T,
    ): T? = control.withLock {
        coroutineContext.ensureActive()
        if (replaceCurrent) teardownFailure?.let { throw it }
        if (mutableTeardownFailed.value || (current != null &&
                (!replaceCurrent || initialVersion != null && initialVersion != ownershipVersion.value))) return@withLock null
        if (!isFresh()) return@withLock null
        coroutineContext.ensureActive()
        exclusive = true
        mutableBusy.value = true
        try {
            if (current != null) {
                closeCurrent().getOrThrow()
                coroutineContext.ensureActive()
                if (!isFresh()) return@withLock null
                coroutineContext.ensureActive()
            }
            val owner = build()
            try {
                coroutineContext.ensureActive()
                val fresh = isFresh()
                coroutineContext.ensureActive()
                if (fresh) {
                    current = owner
                    mutableOwnershipVersion.value++
                    observation = scope.launch {
                        owner.activity.collect { mutableBusy.value = mutableTeardownFailed.value || exclusive || owner.isBusy }
                    }
                    return@withLock owner
                }
            } catch (failure: Throwable) {
                closeOwner(owner).exceptionOrNull()?.let { appendReleaseFailure(failure, it) }
                throw failure
            }
            closeOwner(owner).getOrThrow()
            null
        } finally {
            exclusive = false
            mutableBusy.value = mutableTeardownFailed.value || (current?.isBusy ?: false)
        }
    }

    suspend fun <T> use(owner: RuntimeOwner, action: suspend () -> T): T? {
        if (artifactUpdateReserved.value) return null
        return control.withLock {
            if (current !== owner || mutableTeardownFailed.value) return@withLock null
            exclusive = true
            mutableBusy.value = true
            try { action() } finally {
                exclusive = false
                mutableBusy.value = mutableTeardownFailed.value || owner.isBusy
            }
        }
    }

    /** Reserve before the event returns; never enqueue an update behind other work. */
    internal fun tryUpdateArtifact(
        owner: RuntimeOwner,
        requestScope: CoroutineScope,
        isFresh: () -> Boolean,
        action: suspend () -> Unit,
    ): Job? {
        if (!control.tryLock()) return null
        var reserved = false
        try {
            if (!isCurrent(owner) || owner.isBusy || !isFresh()) return null
            val job = requestScope.launch(start = CoroutineStart.LAZY) {
                coroutineContext.ensureActive()
                if (isCurrent(owner) && !owner.isBusy && isFresh()) action()
            }
            artifactUpdateJob = job
            exclusive = true
            mutableArtifactUpdateReserved.value = true
            mutableBusy.value = true
            reserved = true
            // Also releases a lazy job cancelled before it could enter its body.
            job.invokeOnCompletion {
                artifactUpdateJob = null
                exclusive = false
                mutableArtifactUpdateReserved.value = false
                mutableBusy.value = mutableTeardownFailed.value || owner.isBusy
                control.unlock()
            }
            job.start()
            return job
        } finally {
            if (!reserved) control.unlock()
        }
    }

    private fun cancelArtifactUpdate(owner: RuntimeOwner? = current) {
        val job = artifactUpdateJob
        if (owner != null && current === owner) job?.cancel()
    }

    suspend fun saveIfIdle(retainOwner: suspend (RuntimeOwner) -> Boolean, commit: suspend () -> Unit): Boolean {
        if (exclusive || current?.isBusy == true || mutableTeardownFailed.value) return false
        return control.withLock {
            if (current?.isBusy == true || mutableTeardownFailed.value) return@withLock false
            exclusive = true
            mutableBusy.value = true
            try {
                val retain = current?.let { retainOwner(it) } == true
                if (!retain) closeCurrent().getOrThrow()
                coroutineContext.ensureActive()
                commit()
                true
            } finally {
                exclusive = false
                mutableBusy.value = mutableTeardownFailed.value || (current?.isBusy ?: false)
            }
        }
    }

    /** Language commits never steal an owner that won the gate after disposal. */
    suspend fun saveIfUnowned(commit: suspend () -> Boolean): Boolean = control.withLock {
        coroutineContext.ensureActive()
        if (current != null || mutableTeardownFailed.value) return@withLock false
        exclusive = true
        mutableBusy.value = true
        try { commit() } finally {
            exclusive = false
            mutableBusy.value = mutableTeardownFailed.value || (current?.isBusy ?: false)
        }
    }
    /** Only the live output preference may be patched while this exact owner is active. */
    suspend fun saveSpeechOutput(
        owner: ConversationRuntimeOwner?,
        isFresh: () -> Boolean,
        commit: suspend () -> Boolean,
    ): Boolean = control.withLock {
        coroutineContext.ensureActive()
        if (mutableTeardownFailed.value || current !== owner || !isFresh()) return@withLock false
        commit()
    }

    /** Check ownership and persisted freshness before any factory or teardown side effect. */
    suspend fun <T : RuntimeOwner> createIfUnowned(
        isFresh: suspend () -> Boolean,
        build: suspend () -> T,
    ): T? = admit(replaceCurrent = false, isFresh = isFresh, build = build)

    /** A rejected factory is not contention. Only a live competing owner warrants a wait. */
    internal suspend fun awaitRelease(version: Long, isFresh: () -> Boolean): Boolean {
        if (!isFresh() || teardownFailed.value) return false
        if (version == ownershipVersion.value && current == null) return false
        combine(ownershipVersion, teardownFailed) { next, failed -> next != version || failed }.first { it }
        coroutineContext.ensureActive()
        return !teardownFailed.value && isFresh()
    }

    suspend fun release(owner: RuntimeOwner) {
        cancelArtifactUpdate(owner)
        val interruptionFailure = try {
            owner.interrupt()
            null
        } catch (failure: Throwable) {
            failure
        }
        val result = withContext(NonCancellable) {
            control.withLock {
                if (current === owner) {
                    exclusive = true
                    mutableBusy.value = true
                    try { closeCurrent(interruptionFailure) } finally {
                        exclusive = false
                        mutableBusy.value = mutableTeardownFailed.value || (current?.isBusy ?: false)
                    }
                } else {
                    var failure = interruptionFailure
                    try {
                        owner.closeAndJoin().exceptionOrNull()?.let { failure = appendReleaseFailure(failure, it) }
                    } catch (closing: Throwable) {
                        failure = appendReleaseFailure(failure, closing)
                    }
                    if (failure == null) Result.success(Unit) else Result.failure(requireNotNull(failure))
                }
            }
        }
        result.getOrThrow()
    }

    suspend fun closeAndJoin() {
        cancelArtifactUpdate()
        val result = withContext(NonCancellable) {
            control.withLock {
                exclusive = true
                mutableBusy.value = true
                try { closeCurrent() } finally {
                    exclusive = false
                    mutableBusy.value = mutableTeardownFailed.value || (current?.isBusy ?: false)
                }
            }
        }
        result.getOrThrow()
    }

    private suspend fun closeCurrent(interruptionFailure: Throwable? = null): Result<Unit> {
        teardownFailure?.let { return Result.failure(it) }
        val old = current ?: return Result.success(Unit)
        val result = closeOwner(old, interruptionFailure)
        if (result.isSuccess) {
            observation?.cancel()
            observation = null
            current = null
            mutableOwnershipVersion.value++
        }
        return result
    }

    /** Also used for a stale, unpublished build while the same gate is still held. */
    private suspend fun closeOwner(old: RuntimeOwner, interruptionFailure: Throwable? = null): Result<Unit> {
        var failure = interruptionFailure
        try { old.interrupt() } catch (interrupted: Throwable) {
            failure = appendReleaseFailure(failure, interrupted)
        }
        try {
            withContext(NonCancellable) { old.closeAndJoin() }
                .exceptionOrNull()?.let { failure = appendReleaseFailure(failure, it) }
        } catch (closing: Throwable) {
            failure = appendReleaseFailure(failure, closing)
        }
        failure?.let {
            teardownFailure = it
            mutableTeardownFailed.value = true
            mutableBusy.value = true
            return Result.failure(it)
        }
        return Result.success(Unit)
    }
}

/** One mount's admission right; mode state and presentation never leave the route. */
internal class RuntimeOwnerTransition(private val owners: RuntimeOwnerController) {
    private var initialVersion: Long? = owners.ownershipVersion.value

    suspend fun <T : RuntimeOwner> open(
        isFresh: () -> Boolean,
        dispose: (suspend () -> Unit)? = null,
        create: suspend (Long?) -> T?,
        publish: (T) -> Unit,
        unavailable: () -> Unit,
    ) {
        if (!isFresh()) return
        val observed = initialVersion
        initialVersion = null
        try {
            if (dispose != null) withContext(NonCancellable) { dispose() }
            coroutineContext.ensureActive()
            if (!isFresh()) return
            val owner = create(observed)
            if (owner != null) {
                try {
                    coroutineContext.ensureActive()
                    if (isFresh() && owners.isCurrent(owner)) {
                        publish(owner)
                        return
                    }
                } catch (failure: Throwable) {
                    try { owners.release(owner) } catch (closing: Throwable) { appendReleaseFailure(failure, closing) }
                    throw failure
                }
                owners.release(owner)
                return
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Only current failures are visible. A failed release is sticky on the controller.
        }
        coroutineContext.ensureActive()
        if (isFresh()) unavailable()
    }

    /** Start undispatched so revocation precedes the next UI event. Never await release under the gate. */
    suspend fun changeLanguagePair(
        isFresh: () -> Boolean,
        dispose: suspend () -> Unit,
        save: suspend () -> Boolean,
        saveFailed: () -> Unit,
    ) {
        initialVersion = null
        coroutineContext.ensureActive()
        if (!isFresh() || owners.artifactUpdateReserved.value) return
        try {
            withContext(NonCancellable) { dispose() }
            coroutineContext.ensureActive()
            if (!isFresh() || owners.teardownFailed.value) return
            if (save()) return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A stale save cannot report an error on the next selection.
        }
        coroutineContext.ensureActive()
        if (!owners.teardownFailed.value && isFresh()) saveFailed()
    }
}

/** Pipeline-only observation wrappers borrow the real delegates; the owner keeps readiness and teardown. */
internal class ConversationDelegateDecorators(
    val translation: (TranslationEngine) -> TranslationEngine,
    val output: (ConversationSpeechOutput) -> ConversationSpeechOutput,
)

class ConversationRuntimeOwner internal constructor(
    val config: ConversationSessionConfig,
    models: ConversationModelRepository,
    val capture: SpeechCaptureEngine,
    val recognition: ConversationRecognitionEngine,
    val translation: TranslationEngine,
    val output: ConversationSpeechOutput,
    private val scope: CoroutineScope,
    speechOutputEnabled: Boolean = true,
    delegateDecorators: ConversationDelegateDecorators? = null,
) : RuntimeOwner {
    /** The real screen and pipeline share this boundary and the owner's exact recognizer. */
    val models: ConversationModelRepository = ConversationResources(models, recognition)
    val pipeline = ConversationPipeline(
        capture, recognition, this.models,
        delegateDecorators?.translation?.invoke(translation) ?: translation,
        delegateDecorators?.output?.invoke(output) ?: output,
        scope, speechOutputEnabled,
    )
    @Volatile private var closed = false
    private val closeLock = Mutex()
    private var closeResult: Result<Unit>? = null
    override val isBusy: Boolean get() = closed || pipeline.state.value.sessionActive
    override val activity: StateFlow<Boolean> = pipeline.state.map { closed || it.sessionActive }
        .stateIn(scope, SharingStarted.Eagerly, false)

    override fun interrupt() { pipeline.interruptCurrent() }

    override suspend fun closeAndJoin(): Result<Unit> = closeLock.withLock {
        closeResult?.let { return@withLock it }
        withContext(NonCancellable) {
            var failure: Throwable? = null
            try { interrupt() } catch (interrupted: Throwable) {
                failure = appendReleaseFailure(failure, interrupted)
            }
            try {
                pipeline.clear().exceptionOrNull()?.let { failure = appendReleaseFailure(failure, it) }
            } catch (clearing: Throwable) {
                failure = appendReleaseFailure(failure, clearing)
            }
            try { capture.closeAndJoin() } catch (closing: Throwable) {
                failure = appendReleaseFailure(failure, closing)
            }
            try { output.closeAndJoin() } catch (closing: Throwable) {
                failure = appendReleaseFailure(failure, closing)
            }
            try { recognition.closeAndJoin() } catch (closing: Throwable) {
                failure = appendReleaseFailure(failure, closing)
            }
            try { translation.closeAndJoin() } catch (closing: Throwable) {
                failure = appendReleaseFailure(failure, closing)
            }
            try { models.close() } catch (closing: Throwable) {
                failure = appendReleaseFailure(failure, closing)
            }
            closed = true
            scope.cancel()
            (if (failure == null) Result.success(Unit) else Result.failure(requireNotNull(failure)))
                .also { closeResult = it }
        }
    }
}

internal class ListeningRuntimeOwner(
    val pair: LanguagePair,
    private val capture: SpeechCaptureEngine,
    val recognition: ConversationRecognitionEngine?,
    nativeModels: ConversationModelRepository,
    val translation: ListeningTranslationLease,
    private val scope: CoroutineScope,
    streaming: Boolean,
    streamObserver: ListeningStreamObserver?,
    initialPreview: Boolean,
    overlapListeningStages: Boolean = false,
    systemRecognition: Boolean = false,
) : RuntimeOwner {
    val serviceReadiness = if (systemRecognition) requireNotNull(recognition).readinessState else null
    private val selected = recognition?.let { ConversationResources(nativeModels, it) } ?: nativeModels
    val models = object : SpeechModelRepository {
        override val models = selected.models
        override suspend fun install() = selected.install(false)
        override suspend fun isReady(pair: LanguagePair) = pair == this@ListeningRuntimeOwner.pair && selected.isConversationReady(false)
        override fun close() = selected.close()
    }
    val downloadPackages = selected.downloadPackages
    private val directed = object : SpeechRecognitionEngine {
        private val local = (recognition as? NativeConversationRecognitionEngine)?.takeIf { initialPreview && it.incrementalDrafts }
        override val incrementalDrafts = local != null
        override suspend fun recognizeListeningDraft(pair: LanguagePair, snapshot: ListeningDraftSnapshot): String =
            local?.recognizeListeningDraft(snapshot) ?: recognize(pair, snapshot.segment)
        override suspend fun recognize(pair: LanguagePair, segment: SpeechSegment): String {
            val result = checkNotNull(recognition).recognize(segment)
            if (result !is RecognizedUtterance || result.direction != pair) throw UnsupportedSpeechLanguageException()
            return result.text
        }
        override fun close() { recognition?.close() }
    }
    val pipeline = SpeechToTextPipeline(capture, directed, models, translation, scope, policy = SpeechSegmentPolicy.Listening,
        listeningDraftTranslation = translation, listeningStream = streaming, streamObserver = streamObserver,
        initialListeningPreview = initialPreview, overlapListeningStages = overlapListeningStages,
        serviceReadiness = serviceReadiness)
    init {
        scope.launch(Dispatchers.Main) {
            // Don't take the session monitor inline from a lease state update under the lifetime lock.
            translation.listeningDraftEpoch.collect { pipeline.invalidateListeningDraft() }
        }
    }
    override val isBusy get() = pipeline.state.value.sessionActive
    override val activity = pipeline.state.map { it.sessionActive }.stateIn(scope, SharingStarted.Eagerly, false)
    private val closeLock = Mutex()
    private var result: Result<Unit>? = null

    // The mounted route must see the last visible rows before controller-driven teardown clears them.
    @Volatile var onRevoked: ((SpeechPipelineState) -> Unit)? = null

    override fun interrupt() {
        onRevoked?.let { snapshot ->
            onRevoked = null
            snapshot(pipeline.state.value)
        }
        pipeline.revoke()
        scope.cancel()
    }
    override suspend fun closeAndJoin(): Result<Unit> = withContext(NonCancellable) {
        closeLock.withLock {
            result?.let { return@withLock it }
            var failure: Throwable? = null
            suspend fun release(action: suspend () -> Unit) {
                try { action() } catch (e: Throwable) { failure = appendReleaseFailure(failure, e) }
            }
            release { interrupt() }
            release { scope.coroutineContext[Job]?.join() }
            release { pipeline.clear() }
            release { capture.closeAndJoin() }
            release { recognition?.closeAndJoin() }
            release { translation.closeAndJoin() }
            release { models.close() }
            (failure?.let { Result.failure<Unit>(it) } ?: Result.success(Unit)).also { result = it }
        }
    }
}

private class ConversationResources(
    private val native: ConversationModelRepository,
    private val recognition: ConversationRecognitionEngine,
) : ConversationModelRepository {
    override val models: StateFlow<List<SpeechModelStatus>> get() = native.models
    override val downloadPackages: StateFlow<List<SpeechModelStatus>> get() = native.downloadPackages
    override suspend fun install(speechOutputRequired: Boolean) {
        native.install(speechOutputRequired)
        recognition.install()
    }
    override suspend fun isConversationReady(speechOutputRequired: Boolean): Boolean {
        // Recheck recognition even when a native package is missing: expose the actual OS state.
        val recognitionReady = recognition.readiness() == SpeechRecognitionReadiness.READY
        return native.isConversationReady(speechOutputRequired) && recognitionReady
    }
    // The owner awaits recognition release once, before closing this native projection.
    override fun close() = native.close()
}

class TextRuntimeOwner(val config: TextRuntimeConfig, val translation: TranslationEngine) : RuntimeOwner {
    private val mutableActivity = MutableStateFlow(false)
    override val activity: StateFlow<Boolean> = mutableActivity.asStateFlow()
    @Volatile private var closed = false
    @Volatile private var activeOperation: Job? = null
    private val closeLock = Mutex()
    private var closeResult: Result<Unit>? = null
    override val isBusy: Boolean get() = closed || mutableActivity.value
    suspend fun <T> operation(action: suspend () -> T): T {
        check(!closed)
        activeOperation = coroutineContext[Job]
        mutableActivity.value = true
        try { return action() } finally {
            activeOperation = null
            mutableActivity.value = false
        }
    }
    override fun interrupt() { activeOperation?.cancel() }
    override suspend fun closeAndJoin(): Result<Unit> = closeLock.withLock {
        closeResult?.let { return@withLock it }
        withContext(NonCancellable) {
            interrupt()
            runCatching { translation.closeAndJoin() }.also {
                closed = true
                closeResult = it
            }
        }
    }
}

/** Add distinct actual lease faults without manufacturing copies or creating cause cycles. */
internal fun appendReleaseFailure(first: Throwable?, next: Throwable): Throwable {
    if (first == null) return next
    if (first !== next && !containsReleaseFailure(first, next) && !containsReleaseFailure(next, first)) {
        first.addSuppressed(next)
    }
    return first
}

private fun containsReleaseFailure(root: Throwable, target: Throwable): Boolean {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val pending = ArrayDeque<Throwable>()
    pending.add(root)
    while (pending.isNotEmpty()) {
        val current = pending.removeLast()
        if (current === target) return true
        if (!seen.add(current)) continue
        current.cause?.let(pending::addLast)
        current.suppressed.forEach(pending::addLast)
    }
    return false
}
