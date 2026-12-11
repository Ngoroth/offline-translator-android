package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal class ListeningStreamIngress(
    scope: CoroutineScope,
    direction: LanguagePair,
    private val listener: ListeningStreamCaptureListener,
    private val observer: ListeningStreamObserver?,
    private val vad: ListeningEndpointDetector,
    private val decode: (FloatArray, Long, Int) -> WhisperWindow,
    private val stopInput: () -> Unit,
) : AutoCloseable {
    private val lock = Any()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pcm = ShortArray(480_000)
    private val waveform = FloatArray(192_000)
    private val endpoints = ArrayDeque<Long>()
    private val scheduledEnds = ArrayDeque<Long>()
    private val sequence = ListeningWindowSequence(direction)
    private var accepted = 0L
    private var offered = 0L
    private var oldest = 0L
    private var covered = 0L
    private var nextTick = 48_000L
    private var busy = false
    private var flush: Boolean? = null
    private var failure: SpeechPipelineError? = null
    private val headroom = { synchronized(lock) {
        flush == null && endpoints.isEmpty() && pcm.size - (accepted - oldest) >= waveform.size
    } }
    private val worker = scope.launch(Dispatchers.Default) { process() }

    fun accept(input: ShortArray, count: Int) {
        val full = synchronized(lock) {
            if (flush != null) return
            offered += count
            val take = minOf(count, (pcm.size - (accepted - oldest)).toInt())
            var offset = 0
            while (offset < take) {
                val index = (accepted % pcm.size).toInt()
                val part = minOf(take - offset, pcm.size - index)
                input.copyInto(pcm, index, offset, offset + part)
                accepted += part
                offset += part
            }
            vad.accept(input, take) { endpoint ->
                scheduleThrough(endpoint)
                endpoints.addLast(endpoint)
                nextTick = endpoint + 48_000
            }
            skipIdle()
            scheduleThrough(accepted)
            if (take < count) {
                failure = captureFailure
                flush = true
            }
            take < count
        }
        if (full) stopInput()
        signal.trySend(Unit)
    }

    suspend fun finish(drain: Boolean) {
        synchronized(lock) { if (flush == null) flush = drain }
        signal.trySend(Unit)
        worker.join()
        failure?.let {
            val missing = (offered - admittedThrough).coerceAtLeast(0)
            observer?.observe("audioGap", mapOf("offered" to offered, "unprocessed" to missing))
            listener.failListeningStream(it, missing)
        }
    }

    override fun close() {
        signal.close()
        worker.cancel()
        vad.close()
    }

    private data class Window(val start: Long, val end: Long, val endpoint: Boolean, val reuse: Boolean)
    private var admittedThrough = 0L

    private fun skipIdle() {
        if (busy || endpoints.isNotEmpty() || oldest != covered || vad.idleThrough <= oldest) return
        val from = oldest
        oldest = vad.idleThrough
        covered = oldest
        admittedThrough = oldest
        nextTick = oldest + 48_000
        scheduledEnds.clear()
        observer?.observe("idlePcm", mapOf("startSample" to from, "endSample" to oldest))
    }

    // Keep the earliest due packet boundary even when the decoder is behind. The queue grows
    // by at most one entry per stride of retained PCM, not one entry per delivered packet.
    private fun scheduleThrough(limit: Long) {
        while (nextTick <= limit) {
            val end = if (limit - nextTick < 512) limit else nextTick
            scheduledEnds.addLast(end)
            nextTick = end + 24_000
        }
    }

    private fun next(): Window? {
        if (flush == false) return null
        skipIdle()
        if (endpoints.isEmpty() && oldest == covered && !vad.hasVoice) return null
        val terminal = endpoints.firstOrNull() ?: accepted.takeIf { flush == true && it > oldest }
        while (scheduledEnds.firstOrNull()?.let { it <= covered } == true) scheduledEnds.removeFirst()
        val ceiling = oldest + waveform.size
        val due = scheduledEnds.firstOrNull()
        val end = minOf(terminal ?: Long.MAX_VALUE, due ?: Long.MAX_VALUE, ceiling)
        val close = terminal == end
        if (!close && end == ceiling && end <= covered && accepted > end) {
            throw InvalidWhisperWindow(WhisperWindowIssue.STALLED)
        }
        if (end > accepted || !close && end <= covered) return null
        if (close && end == covered) return Window(oldest, end, true, true)
        val start = oldest
        for (i in 0 until (end - start).toInt()) waveform[i] = pcm[((start + i) % pcm.size).toInt()] / 32768f
        busy = true
        return Window(start, end, close, false)
    }

    private suspend fun process() {
        var last: WhisperWindow? = null
        try {
            while (true) {
                val request = synchronized(lock) {
                    next().also { if (it == null && flush != null) return }
                }
                if (request == null) {
                    observer?.observe("awaitPcm", emptyMap())
                    if (signal.receiveCatching().isClosed) return
                    continue
                }
                val start = System.nanoTime()
                if (!request.reuse) observer?.observe("windowRequested", mapOf("startSample" to request.start,
                    "endSample" to request.end, "startNs" to start, "endpoint" to request.endpoint))
                val result = try {
                    if (request.reuse) checkNotNull(last) else decode(waveform, request.start, (request.end - request.start).toInt())
                } catch (failure: InvalidWhisperWindow) {
                    observer?.observe("windowRejected", mapOf("startSample" to request.start, "endSample" to request.end,
                        "reason" to failure.reason.name))
                    throw failure
                }
                val end = System.nanoTime()
                if (!request.reuse) observer?.observe("window", mapOf("startSample" to request.start,
                    "endSample" to request.end, "startNs" to start, "endNs" to end, "bridge" to "listening_whisper",
                    "endpoint" to request.endpoint, "direction" to result.direction.toString(),
                    "segmentCount" to result.nativeSegmentCount, "alignedCount" to result.spans.size,
                    "alignedBounds" to result.spans.map { listOf(it.startSample, it.endSample) },
                    "tokenTimestamps" to result.nativeTokenTimestamps, "unaligned" to result.unalignedTail.isNotBlank(),
                    "unalignedCodePoints" to result.unalignedTail.codePointCount(0, result.unalignedTail.length),
                    "degradation" to (result.degradation?.name ?: "NONE")))
                synchronized(lock) {
                    if (flush == false) return
                    covered = request.end
                    while (scheduledEnds.firstOrNull()?.let { it <= covered } == true) scheduledEnds.removeFirst()
                    busy = false
                }
                val block = if (request.endpoint) sequence.prepareClose(result) else sequence.refresh(result)
                observer?.observe("agreement", mapOf("covered" to request.end, "settled" to sequence.settledSample,
                    "candidate" to block?.text.orEmpty()))
                if (request.endpoint) {
                    if (block != null && !listener.closeListeningBlock(block.toCaptureBlock())) {
                        halt(captureFailure)
                        return
                    }
                    sequence.commitClose(request.end)
                    observer?.observe("closure", mapOf("endSample" to request.end, "text" to block?.text.orEmpty()))
                    synchronized(lock) {
                        if (endpoints.firstOrNull() == request.end) endpoints.removeFirst()
                        admittedThrough = request.end
                        oldest = request.end
                    }
                    last = null
                } else {
                    synchronized(lock) {
                        val settled = sequence.settledSample
                        oldest = maxOf(oldest, minOf(settled - 24_000, sequence.anchorStart ?: settled))
                    }
                    listener.refreshListeningBlock(block?.toCaptureBlock(), headroom)
                    last = result
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: InvalidWhisperWindow) {
            observer?.observe("streamRejected", mapOf("reason" to invalid.reason.name))
            halt(if (invalid.reason == WhisperWindowIssue.STALLED) captureFailure else recognitionFailure)
        } catch (_: ListeningCapacityExceeded) {
            val retained = sequence.retainedBlock()
            if (retained != null && listener.closeListeningBlock(retained.toCaptureBlock())) {
                admittedThrough = sequence.settledSample
            }
            halt(captureFailure)
        } catch (_: Exception) {
            halt(recognitionFailure)
        }
    }

    private fun halt(error: SpeechPipelineError) {
        synchronized(lock) {
            failure = failure ?: error
            flush = false
        }
        stopInput()
    }

    private fun ListeningWindowSequence.Block.toCaptureBlock() = ListeningBlock(text, start, end)

    private companion object {
        val captureFailure = SpeechPipelineError(SpeechFailureStage.CAPTURE, SpeechFailureReason.AUDIO_READ_FAILED)
        val recognitionFailure = SpeechPipelineError(SpeechFailureStage.RECOGNITION, SpeechFailureReason.RECOGNITION_FAILED)
    }
}

internal class ListeningEndpointDetector(
    private val threshold: Float,
    private val onset: Int,
    private val silenceThreshold: Int,
    private val score: (FloatArray) -> Float,
    private val release: () -> Unit,
) : AutoCloseable {
    private val frame = FloatArray(576)
    private var size = 0
    private var position = 0L
    private var voice = 0
    private var silence = 0
    var idleThrough = 0L
        private set
    val hasVoice get() = voice > 0 || size > 0 && (64 until 64 + size).any { frame[it] != 0f }

    fun accept(pcm: ShortArray, count: Int, endpoint: (Long) -> Unit) {
        for (i in 0 until count) {
            frame[64 + size++] = pcm[i] / 32768f
            if (size < 512) continue
            position += size
            if (score(frame) >= threshold) {
                voice = minOf(onset, voice + size)
                silence = 0
            } else if (voice < onset) {
                voice = 0
                idleThrough = position
            } else {
                silence += size
                if (silence >= silenceThreshold) {
                    endpoint(position)
                    voice = 0
                    silence = 0
                }
            }
            size = 0
            frame.copyInto(frame, 0, 512, 576)
        }
    }

    override fun close() = release()
}
