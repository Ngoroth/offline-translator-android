package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.SpeechCaptureException
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SherpaSpeechCaptureEngineTest {
    @Test fun cancellationBeforeFirstDispatchReleasesMicrophoneAndSegmenter() = runTest {
        val events = mutableListOf<String>()
        val source = AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { RecordingAudioRecord(events) })
        val mic = source.open()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val reader = scope.launchCaptureReader(
            mic, AutoCloseable { events += "close segmenter" },
            read = { throw CancellationException("reader cancelled") },
            onReleased = { failure -> events += "post-release($failure)" },
        )
        reader.invokeOnCompletion { events += "reader completed" }
        val busy = assertThrows(SpeechCaptureException::class.java) { source.open() }
        assertEquals(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE, busy.reason)

        // close() interrupts the microphone before cancelling the reader scope.
        mic.stop()
        scope.cancel()
        assertEquals(listOf("start", "stop"), events)
        testScheduler.runCurrent()
        val released = listOf("start", "stop", "release microphone", "close segmenter", "post-release(null)", "reader completed")
        assertEquals(released, events)
        reader.join()

        val next = source.open()
        try {
            testScheduler.advanceUntilIdle()
            assertEquals(released + "start", events)
            val stillBusy = assertThrows(SpeechCaptureException::class.java) { source.open() }
            assertEquals(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE, stillBusy.reason)
        } finally {
            next.release()
        }
    }

    private class RecordingAudioRecord(private val events: MutableList<String>) : AudioRecordBoundary {
        override val isInitialized = true
        override fun startRecording() { events += "start" }
        override fun read(buffer: ShortArray): Int = error("unexpected microphone read")
        override fun captureTimestamp(timestamp: CaptureAudioTimestamp): Boolean = error("unexpected timestamp")
        override fun stop() { events += "stop" }
        override fun release() { events += "release microphone" }
    }
}
