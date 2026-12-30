package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface ListeningTranslationLease : TranslationEngine, ListeningDraftTranslation, ListeningPrefixTranslation

/** One retained delegate; route leases revoke work, not healthy installed inference resources. */
internal class TranslationEngineLifetime(
    private val scope: CoroutineScope,
    private val registry: TranslationEngineRegistry,
) {
    private val lock = Any()
    private val slot = Mutex()
    private var foreground = true
    private var closed = false
    private var generation = 0L
    private var delegate: TranslationEngine? = null
    private data class DelegateKey(val engineId: String, val coverage: Set<LanguagePair>, val overlapListeningStages: Boolean)
    private var key: DelegateKey? = null
    private var poison: Throwable? = null
    private val leases = mutableSetOf<Lease>()
    private val noArtifactUpdate = TranslationArtifactUpdateState()

    fun listeningLease(engineId: String, direction: LanguagePair, overlapListeningStages: Boolean = false): ListeningTranslationLease =
        lease(engineId, setOf(direction), exact = !registry.sharesModelAcrossDirections(engineId),
            overlapListeningStages = overlapListeningStages)

    fun lease(engineId: String, pairs: Set<LanguagePair>): TranslationEngine = lease(engineId, pairs, exact = false)

    private fun lease(engineId: String, pairs: Set<LanguagePair>, exact: Boolean, overlapListeningStages: Boolean = false): Lease {
        registry.validate(engineId, pairs)
        val selected = pairs.toSet()
        val pair = selected.first()
        val coverage = if (exact) selected else setOf(pair, pair.reverse())
        require(selected.all { it in coverage }) { "Select one unordered language pair" }
        return synchronized(lock) {
            check(!closed)
            poison?.let { throw it }
            Lease(selected, DelegateKey(engineId, coverage, overlapListeningStages)).also { leases.add(it) }
        }
    }

    fun enterForeground() = synchronized(lock) { if (!closed) foreground = true }
    fun leaveForeground() { invalidate(background = true) }
    fun trimMemory() { invalidate(background = false) }

    private fun invalidate(background: Boolean) {
        synchronized(lock) {
            if (closed) return
            if (background) foreground = false
            generation++
            leases.forEach { it.invalidate() }
            // Undispatched launch queues teardown before a fast resume can acquire the slot.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                // Cleanup faults are retained as poison and rethrown at every consumer boundary.
                withContext(NonCancellable) { slot.withLock { runCatching { discard() } } }
            }
        }
    }

    suspend fun invalidateSelection(engineId: String, pair: LanguagePair) {
        val selected = DelegateKey(engineId, setOf(pair, pair.reverse()), overlapListeningStages = false)
        if (synchronized(lock) { key == null || key == selected }) return
        invalidate(background = false)
        slot.withLock { poison?.let { throw it } }
    }

    private suspend fun discard() {
        synchronized(lock) { poison?.let { throw it } }
        val old = synchronized(lock) {
            leases.forEach {
                it.detachDelegate(delegate)
            }
            delegate
        }
        var failure: Throwable? = null
        try { old?.awaitIdle() } catch (draining: Throwable) { failure = draining }
        try { old?.closeAndJoin() } catch (closing: Throwable) {
            failure = appendReleaseFailure(failure, closing)
        }
        if (failure != null) {
            synchronized(lock) { if (poison == null) poison = failure }
            throw requireNotNull(poison)
        }
        synchronized(lock) { delegate = null; key = null }
    }

    suspend fun closeAndJoin() {
        val result = withContext(NonCancellable) {
            runCatching {
                synchronized(lock) {
                    closed = true
                    foreground = false
                    generation++
                    leases.forEach { it.invalidate() }
                }
                slot.withLock {
                    poison?.let { throw it }
                    discard()
                }
            }
        }
        result.getOrThrow()
    }

    private inner class Lease(
        private val requested: Set<LanguagePair>,
        private val selected: DelegateKey,
    ) : ListeningTranslationLease {
        private var revoked = false
        private var closeFailure: Throwable? = null
        private var joined = false
        private var usedDelegate: TranslationEngine? = null
        private val closing = Mutex()
        private val jobs = mutableSetOf<Job>()
        var observation: Job? = null
        private val state = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.MISSING))
        override val preparation = state.asStateFlow()
        private val draftEpoch = MutableStateFlow(0L)
        override val listeningDraftEpoch = draftEpoch.asStateFlow()
        private val updateState = if (registry.supportsArtifactUpdate(selected.engineId)) MutableStateFlow(noArtifactUpdate) else null
        override val artifactUpdate: TranslationArtifactUpdate? = updateState?.let { update ->
            object : TranslationArtifactUpdate {
                override val state = update.asStateFlow()
                override suspend fun update() {
                    if (!state.value.offerAvailable) return
                    operation { engine ->
                        val capability = checkNotNull(engine.artifactUpdate)
                        if (capability.state.value.offerAvailable) capability.update()
                    }
                }
            }
        }

        fun clearArtifactUpdate() { updateState?.value = noArtifactUpdate }

        fun detachDelegate(engine: TranslationEngine?) {
            if (engine != null && usedDelegate === engine && observation != null &&
                state.value.phase == TranslationPreparationPhase.READY) draftEpoch.value++
            observation?.cancel()
            observation = null
            clearArtifactUpdate()
        }

        fun invalidate() {
            draftEpoch.value++
            observation?.cancel()
            observation = null
            state.value = TranslationPreparationState(TranslationPreparationPhase.MISSING)
            clearArtifactUpdate()
            jobs.toList().forEach { it.cancel() }
        }

        private fun publishPreparation(value: TranslationPreparationState) {
            if (value.phase == TranslationPreparationPhase.FAILED && state.value.phase != TranslationPreparationPhase.FAILED) {
                draftEpoch.value++
            }
            state.value = value
        }

        private fun requireListeningDraftEpoch(expected: Long?) {
            if (expected != null && (draftEpoch.value != expected || state.value.phase != TranslationPreparationPhase.READY)) {
                throw CancellationException("Listening draft lease is no longer ready")
            }
        }

        private suspend fun <T> operation(
            expectedDraftEpoch: Long? = null,
            action: suspend (TranslationEngine) -> T,
        ): T {
            val result = coroutineScope {
                val task = async(start = CoroutineStart.LAZY) {
                    try {
                        Result.success(slot.withLock {
                    val version = synchronized(lock) {
                        check(!revoked && !closed && foreground) { "Translation lease is not active" }
                        requireListeningDraftEpoch(expectedDraftEpoch)
                        poison?.let { throw it }
                        generation
                    }
                    if (expectedDraftEpoch != null && key != selected) throw CancellationException("Listening draft delegate was replaced")
                    if (key != selected) discard()
                    val engine = synchronized(lock) {
                        check(version == generation && !revoked && foreground && !closed)
                        requireListeningDraftEpoch(expectedDraftEpoch)
                        delegate ?: registry.create(selected.engineId, selected.coverage, selected.overlapListeningStages).also { delegate = it; key = selected }
                    }
                    synchronized(lock) {
                        check(!revoked && !closed && foreground && version == generation && delegate === engine)
                        usedDelegate = engine
                        observation?.cancel()
                        val capability = updateState?.let { checkNotNull(engine.artifactUpdate) }
                        publishPreparation(engine.preparation.value)
                        requireListeningDraftEpoch(expectedDraftEpoch)
                        if (capability != null) updateState?.value = capability.state.value
                        observation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            fun publish(action: () -> Unit) = synchronized(lock) {
                                if (isActive && !revoked && version == generation && delegate === engine) action()
                            }
                            if (capability != null) launch(start = CoroutineStart.UNDISPATCHED) {
                                capability.state.collect { value -> publish { updateState?.value = value } }
                            }
                            engine.preparation.collect { value -> publish { publishPreparation(value) } }
                        }
                    }
                    try {
                        action(engine).also {
                            if (engine.preparation.value.phase == TranslationPreparationPhase.FAILED) {
                                publishFailure(engine, version)
                                discard()
                            } else synchronized(lock) {
                                if (!revoked && !closed && foreground && version == generation && delegate === engine) {
                                    publishPreparation(engine.preparation.value)
                                    val update = engine.artifactUpdate?.state?.value
                                    if (update != null) leases.forEach {
                                        if (!it.revoked && it.usedDelegate === engine && it.observation != null) {
                                            it.updateState?.value = update
                                        }
                                    }
                                }
                            }
                        }
                    } catch (failure: Throwable) {
                        val delegateFailure = when (failure) {
                            is TranslationFailure.InputLimit, is TranslationFailure.TokenLimit,
                            is TranslationFailure.OutputLimit, is TranslationFailure.InvalidEncoding -> null
                            is TranslationFailure -> failure
                            is CancellationException -> null
                            is Exception -> if (expectedDraftEpoch != null) TranslationFailure.RuntimeLoad(failure) else null
                            else -> null
                        }
                        if (delegateFailure != null || expectedDraftEpoch != null &&
                            engine.preparation.value.phase == TranslationPreparationPhase.FAILED) {
                            publishFailure(engine, version, delegateFailure)
                            withContext(NonCancellable) { discard() }
                        }
                        throw failure
                    }
                        })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        Result.failure<T>(synchronized(lock) { poison ?: failure })
                    }
                }
                val registration = synchronized(lock) {
                    if (revoked || closed || !foreground) IllegalStateException("Translation lease is not active")
                    else poison.also { if (it == null) jobs.add(task) }
                }
                if (registration != null) {
                    task.cancel()
                    return@coroutineScope Result.failure<T>(registration)
                }
                try { task.start(); task.await() } finally { synchronized(lock) { jobs.remove(task) } }
            }
            // Failure objects cross coroutine boundaries as values, never recovered exception copies.
            return result.getOrThrow()
        }

        private fun publishFailure(engine: TranslationEngine, version: Long, failure: TranslationFailure? = null) {
            synchronized(lock) {
                if (revoked || closed || !foreground || version != generation || delegate !== engine) return
                val current = engine.preparation.value
                val terminal = if (current.phase == TranslationPreparationPhase.FAILED) {
                    if (current.lastFailure == null && failure != null) current.copy(lastFailure = failure) else current
                } else TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = failure)
                // Invalidation clears observations, so only leases still observing this generation receive the fault.
                leases.filter { !it.revoked && it.usedDelegate === engine && it.observation != null }
                    .forEach {
                        it.publishPreparation(terminal)
                        it.clearArtifactUpdate()
                    }
            }
        }

        override suspend fun modelAvailability() = operation { it.modelAvailability() }
        override suspend fun prepareLocal() = operation { it.prepareLocal() }
        override suspend fun prepare() = operation { it.prepare() }
        override suspend fun translate(pair: LanguagePair, text: String): String {
            require(pair in requested) { "Translation pair was not selected by this lease" }
            return operation { translateListeningDelegate(it, pair, text) }
        }
        override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
            require(pair in requested) { "Translation pair was not selected by this lease" }
            val epoch = draftEpoch.value
            return operation(expectedDraftEpoch = epoch) { engine ->
                translateListeningDelegate(engine, pair, text, epoch, onPrefix)
            }
        }

        override suspend fun translateListeningDraft(
            epoch: Long, pair: LanguagePair, text: String, onPrefix: ((String) -> Unit)?, admit: () -> Boolean,
        ): String {
            require(pair in requested) { "Translation pair was not selected by this lease" }
            return operation(expectedDraftEpoch = epoch) { engine ->
                if (!admit()) throw CancellationException("Listening draft cut retired before translation admission")
                try {
                    translateListeningDelegate(engine, pair, text, epoch, onPrefix)
                } catch (cancelled: CancellationException) {
                    // Keep the slot until real SDK/native work returns, even if the waiter was cancelled.
                    withContext(NonCancellable) { engine.awaitIdle() }
                    currentCoroutineContext()[ListeningTranslationTiming]?.record("mtNativeDrain")
                    throw cancelled
                }
            }
        }

        private suspend fun translateListeningDelegate(
            engine: TranslationEngine, pair: LanguagePair, text: String, epoch: Long? = null, onPrefix: ((String) -> Unit)? = null,
        ): String {
            val timing = currentCoroutineContext()[ListeningTranslationTiming]
            timing?.record("mtDelegateEnter")
            try {
                if (onPrefix == null || engine !is ListeningPrefixTranslation) return engine.translate(pair, text)
                return coroutineScope {
                    val request = coroutineContext.job
                    engine.translateListeningWithPrefix(pair, text) { prefix ->
                        if (request.isActive && draftEpoch.value == epoch &&
                            engine.preparation.value.phase == TranslationPreparationPhase.READY) onPrefix(prefix)
                    }.also { requireListeningDraftEpoch(epoch) }
                }
            } finally {
                timing?.record("mtDelegateReturn")
            }
        }
        override fun close() {
            synchronized(lock) {
                if (!revoked) { revoked = true; invalidate() }
            }
        }
        override suspend fun closeAndJoin() {
            val result = withContext(NonCancellable) {
                runCatching {
                    close()
                    closing.withLock {
                closeFailure?.let { throw it }
                if (joined) return@withLock
                val active = synchronized(lock) { jobs.toList() }
                active.joinAll()
                try {
                    slot.withLock {
                        poison?.let { throw it }
                        if (delegate === usedDelegate) {
                            try { usedDelegate?.awaitIdle() } catch (draining: Throwable) {
                                try { usedDelegate?.closeAndJoin() } catch (closing: Throwable) {
                                    appendReleaseFailure(draining, closing)
                                }
                                synchronized(lock) { if (poison == null) poison = draining }
                                throw requireNotNull(poison)
                            }
                        }
                    }
                    synchronized(lock) { leases.remove(this@Lease) }
                    joined = true
                } catch (failure: Throwable) {
                    synchronized(lock) {
                        if (poison == null) poison = failure
                        closeFailure = poison
                    }
                    throw requireNotNull(closeFailure)
                }
                    }
                }
            }
            result.getOrThrow()
        }
    }
}
