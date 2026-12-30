package io.github.ngoroth.offlinetranslator.runtime

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsrVad
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Random
import kotlin.math.sin
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Replay the pinned pre-migration endpoint matrix without the reference runtime. */
class CaptureBoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun samples(bytes: ByteArray): ShortArray {
        require(bytes.size % 2 == 0)
        return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    private class Capture : ConversationSpeechCaptureListener {
        var interval = "-1:0"
        override fun onSegment(segment: SpeechSegment) = error("Expected a terminal turn")
        override fun onFailure(reason: SpeechCaptureFailure) = error(reason.name)
        override fun offerPart(startSample: Long, segment: SpeechSegment, cut: ConversationSpeechCut): ConversationSpeechAdmission =
            error("Unexpected cut: $cut")
        override fun onTerminal(startSample: Long, first: SpeechSegment, second: SpeechSegment?, failure: ConversationFailure?) {
            check(second == null && failure == null && interval == "-1:0")
            interval = "$startSample:${first.sampleCount}"
        }
    }

    @Test fun bundledCaptureStartsAndReopensWithFreshState() = runBlocking<Unit> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val file = File.createTempFile("capture-", ".wav", context.cacheDir)
        val input = try {
            assets.open("short-human-en-aisle.wav").use { stream -> file.outputStream().use { stream.copyTo(it) } }
            ConversationProofFixtures.readPcm(file)
        } finally { file.delete() }
        repeat(2) {
            val capture = Capture()
            val padded = ShortArray(8192 + input.size + 32000)
            input.copyInto(padded, 8192)
            TinyAsrVad.createConversation(context, 700).use { reader ->
                check(reader.accept(padded, padded.size, capture))
            }
            check(capture.interval == "15072:35936") { capture.interval }
        }
        TinyAsrVad.createListening(context, 700).use { reader ->
            reader.accept(ShortArray(16000), onSegment = { error("Unexpected speech in silence") })
            reader.flush { error("Unexpected tail in silence") }
        }
    }

    @Test fun compare() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captureFixture") == "true")
        val short = File(context.filesDir, "short-qa")
        val messages = File(short, "samples.tsv").readLines()
        ShortConversationQuality.verifyManifest(messages)
        val human = File(context.filesDir, "qa").listFiles().orEmpty().filter {
            it.name.matches(Regex("common_voice_(en|ru)_[0-9]+[.]raw"))
        }.sortedBy { it.name }
        check(human.size == 48)
        val clips = messages.map { File(short, it.substringBefore('\t') + ".raw") } + human
        val reads = intArrayOf(1, 511, 1600, 97, 2048, 513)
        val content = MessageDigest.getInstance("SHA-256")
        val actual = StringBuilder()
        for (clip in clips) {
            check(clip.length() in 2..1_000_000)
            val bytes = clip.readBytes()
            content.update(bytes)
            val input = samples(bytes)
            for (gain in listOf(1, 10)) {
                val padded = ShortArray(8192 + input.size + 32000)
                for (i in input.indices) padded[8192 + i] = (input[i] / gain).toShort()
                val capture = Capture()
                TinyAsrVad.createConversation(context, 700).use { reader ->
                    var index = 0
                    var offset = 0
                    while (offset < padded.size) {
                        val count = minOf(padded.size - offset, reads[index++ % reads.size])
                        if (reader.accept(padded, count, capture, offset)) break
                        offset += count
                    }
                }
                actual.appendLine("${clip.nameWithoutExtension} $gain ${capture.interval}")
            }
        }
        check(content.digest().joinToString("") { "%02x".format(it) } ==
            "930d2be717a30c308623ae33a5356b75462c9a83016515602d0789fe49f9ae47") { "Unexpected speech fixtures or order" }
        val wav = File(context.filesDir, "listening-proof/inputs/listening-latency.wav")
        check(wav.length() == 9_600_044L)
        val lecture = samples(wav.readBytes().copyOfRange(44, 9_600_044).also {
            check(sha256(it) == "1b4d78d88d0450252ee5733861c8774ee1414372e36b148ce721c419ad7aa2bc")
        })
        val random = Random(2043)
        for (id in listOf("silence", "white", "hum", "lecture")) {
            val input = when (id) {
                "lecture" -> lecture
                "hum" -> ShortArray(960000) { (5000 * sin(2 * Math.PI * 50 * it / 16000) + 45 * random.nextGaussian()).toInt().toShort() }
                "white" -> ShortArray(960000) { (1500 * random.nextGaussian()).toInt().toShort() }
                else -> ShortArray(960000)
            }
            TinyAsrVad.createListening(context, 700, earlyBoundaries = true).use { reader ->
                val emit: (SpeechSegment) -> Unit = { actual.appendLine("$id ${reader.segmentStart}:${it.sampleCount}") }
                var index = 0
                var offset = 0
                while (offset < input.size) {
                    val count = minOf(input.size - offset, reads[index++ % reads.size])
                    reader.accept(input, offset, count, emit)
                    offset += count
                }
                reader.flush(emit)
                check(reader.acceptedSampleCount == input.size.toLong())
            }
        }
        // Exact ordered intervals from the 1.0.0 pre-migration reference, including non-detections.
        val digest = sha256(actual.toString().toByteArray())
        check(digest == "237a969760169e0b8a00c01788e46d215c47609efba8d1e1c628bc2cd588e172") {
            "Unexpected capture intervals: $digest\n$actual"
        }
    }
}
