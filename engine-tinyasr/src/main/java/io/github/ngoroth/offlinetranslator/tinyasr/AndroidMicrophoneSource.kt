package io.github.ngoroth.offlinetranslator.tinyasr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Owns one foreground microphone. The caller must stop it when the screen leaves the foreground. */
internal class AndroidMicrophoneSource private constructor(
    private val hasPermission: () -> Boolean,
    private val createRecord: () -> AudioRecordBoundary?,
    private val clockNanos: () -> Long = System::nanoTime,
) {
    constructor(context: Context) : this(
        hasPermission = {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        },
        createRecord = { createPlatformRecord(context) },
    )

    internal constructor(
        hasPermission: () -> Boolean,
        factory: AudioRecordBoundaryFactory,
        clockNanos: () -> Long = System::nanoTime,
    ) : this(hasPermission, factory::create, clockNanos)

    private val active = AtomicBoolean(false)
    @Volatile private var openReleaseFailure: Throwable? = null

    fun throwIfReleaseFailed() { openReleaseFailure?.let { throw it } }

    fun open(): Session {
        throwIfReleaseFailed()
        checkPermission()
        if (!active.compareAndSet(false, true)) {
            throw SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
        }

        var record: AudioRecordBoundary? = null
        try {
            checkPermission()
            record = createRecord() ?: throw SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
            if (!record.isInitialized) {
                throw SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
            }
            record.startRecording()
            // AudioRecord can return normally from startRecording after a native start failure.
            if (!record.isRecording) {
                throw SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
            }
            return Session(record, clockNanos) { active.set(false) }
        } catch (caught: Throwable) {
            val failure = when (caught) {
                is SecurityException -> SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED, caught)
                is IllegalArgumentException, is IllegalStateException ->
                    SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE, caught)
                else -> caught
            }
            try {
                record?.release()
                active.set(false)
            } catch (release: Throwable) {
                if (failure !== release && caught !== release) failure.addSuppressed(release)
                openReleaseFailure = failure
            }
            throw failure
        }
    }

    private fun checkPermission() {
        val granted = try {
            hasPermission()
        } catch (failure: SecurityException) {
            throw SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED, failure)
        }
        if (!granted) throw SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED)
    }

    class Session internal constructor(
        private val record: AudioRecordBoundary,
        private val clockNanos: () -> Long,
        private val onReleased: () -> Unit,
    ) {
        private val stopped = AtomicBoolean(false)
        private val releaseLock = Any()
        private var releaseResult: Result<Unit>? = null
        private val timestamp = CaptureAudioTimestamp()
        private var samplesRead = 0L
        private var anchorFrame = 0L
        private var anchorNanos = 0L
        private var measuredAnchor = false
        // Installed only by Conversation, before dispatching the single reader.
        internal var onPermissionDenied: (() -> Unit)? = null

        suspend fun read(buffer: ShortArray, retainReadOnStop: Boolean = false): Int = try {
            withContext(Dispatchers.IO) {
                if (stopped.get()) return@withContext 0
                val count = try {
                    record.read(buffer)
                        .also { count ->
                            if (count > 0) {
                                check(count <= buffer.size) { "Invalid microphone sample count" }
                                samplesRead += count
                                if (record.captureTimestamp(timestamp) &&
                                    timestamp.framePosition >= 0 && timestamp.nanoTime > 0) {
                                    anchorFrame = timestamp.framePosition
                                    anchorNanos = timestamp.nanoTime
                                    measuredAnchor = true
                                } else if (!measuredAnchor) {
                                    // Read completion estimates the last drained sample, never speech end itself.
                                    anchorFrame = samplesRead
                                    anchorNanos = clockNanos()
                                }
                            }
                        }
                } catch (failure: SecurityException) {
                    // Revoke queued audio on the detecting thread, before dispatch or recorder teardown.
                    onPermissionDenied?.invoke()
                    throw SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED, failure)
                } catch (failure: IllegalStateException) {
                    if (stopped.get()) return@withContext 0
                    throw SpeechCaptureException(SpeechCaptureFailure.READ_FAILED, failure)
                }
                if (count < 0 && !stopped.get()) {
                    throw SpeechCaptureException(SpeechCaptureFailure.READ_FAILED)
                }
                if (count == 0 && !stopped.get()) delay(10)
                // Stop must not discard PCM that the platform already copied for Listening.
                if (stopped.get() && (!retainReadOnStop || count <= 0)) 0 else count
            }
        } catch (failure: CancellationException) {
            releaseAfterReadFailure(failure)
            throw failure
        } catch (failure: SpeechCaptureException) {
            releaseAfterReadFailure(failure)
            throw failure
        }

        private fun releaseAfterReadFailure(failure: Throwable) {
            try {
                release()
            } catch (release: Throwable) {
                if (failure !== release) failure.addSuppressed(release)
            }
        }

        val isStopped: Boolean get() = stopped.get()

        /** Maps a VAD sample boundary into AudioRecord's monotonic sample clock. */
        fun speechEndTime(endSample: Long): Pair<Long, Boolean>? {
            if (anchorNanos <= 0 || endSample < 0 || endSample > samplesRead) return null
            val nanos = anchorNanos + (endSample - anchorFrame) * NANOS_PER_SAMPLE
            return if (nanos > 0) nanos to measuredAnchor else null
        }

        @Synchronized
        fun stop() {
            if (stopped.compareAndSet(false, true)) {
                try {
                    record.stop()
                } catch (_: IllegalStateException) {
                    // AudioRecord may have stopped itself after a permission or device change.
                } catch (_: SecurityException) {
                    // Release still runs even if app-op revocation prevents stop().
                }
            }
        }

        fun release() = synchronized(releaseLock) {
            val result = releaseResult ?: runCatching {
                val stopFailure = runCatching { stop() }.exceptionOrNull()
                try {
                    record.release()
                    onReleased()
                } catch (failure: Throwable) {
                    if (stopFailure == null || stopFailure === failure) throw failure
                    stopFailure.addSuppressed(failure)
                }
                if (stopFailure != null) throw stopFailure
            }.also { releaseResult = it }
            result.getOrThrow()
        }
    }

    companion object {
        const val RATE = 16_000
        private const val NANOS_PER_SAMPLE = 1_000_000_000L / RATE
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT

        private fun createPlatformRecord(context: Context): AudioRecordBoundary? {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Microphone permission is not granted")
            }
            val minimum = AudioRecord.getMinBufferSize(RATE, CHANNEL, FORMAT)
            if (minimum <= 0) return null
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                CHANNEL,
                FORMAT,
                maxOf(minimum, 4 * 1_024),
            )
            return PlatformAudioRecordBoundary(record)
        }
    }
}

internal fun interface AudioRecordBoundaryFactory {
    fun create(): AudioRecordBoundary?
}

internal class CaptureAudioTimestamp {
    var framePosition: Long = 0
    var nanoTime: Long = 0
}

internal interface AudioRecordBoundary {
    val isInitialized: Boolean
    val isRecording: Boolean
    fun startRecording()
    fun read(buffer: ShortArray): Int
    fun captureTimestamp(timestamp: CaptureAudioTimestamp): Boolean
    fun stop()
    fun release()
}

private class PlatformAudioRecordBoundary(private val record: AudioRecord) : AudioRecordBoundary {
    private val timestamp = AudioTimestamp()
    override val isInitialized: Boolean get() = record.state == AudioRecord.STATE_INITIALIZED
    override val isRecording: Boolean get() = record.recordingState == AudioRecord.RECORDSTATE_RECORDING

    override fun startRecording() = record.startRecording()

    override fun read(buffer: ShortArray): Int =
        record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)

    override fun captureTimestamp(timestamp: CaptureAudioTimestamp): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        val result = try {
            record.getTimestamp(this.timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
        } catch (_: IllegalStateException) {
            return false
        }
        if (result != AudioRecord.SUCCESS) return false
        timestamp.framePosition = this.timestamp.framePosition
        timestamp.nanoTime = this.timestamp.nanoTime
        return true
    }

    override fun stop() = record.stop()

    override fun release() = record.release()
}
