package app.roadlink.audio

import app.roadlink.core.audio.JitterBuffer
import app.roadlink.core.audio.Level
import app.roadlink.core.audio.VoiceFormat
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the same C sources that ship in the APK. */
class OpusTest {
    /** Voice-like: a gliding fundamental with harmonics and a syllable envelope. */
    private fun speech(frames: Int, pitch: Int = 140): List<ShortArray> {
        var phase = 0.0
        return List(frames) { f ->
            ShortArray(VoiceFormat.FRAME_SAMPLES) { i ->
                val t = (f * VoiceFormat.FRAME_SAMPLES + i) / 16000.0
                phase += 2 * PI * (pitch + 30 * sin(2 * PI * 0.7 * t)) / 16000
                val envelope = 0.55 + 0.45 * sin(2 * PI * 4 * t)
                ((1..12).sumOf { sin(phase * it) / it } * envelope * 6000).toInt().toShort()
            }
        }
    }

    private fun correlation(a: ShortArray, b: ShortArray): Double {
        var best = 0.0
        for (lag in 0 until 400) {
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (i in 0 until minOf(a.size, b.size - lag)) { ab += a[i] * b[i + lag].toDouble(); aa += a[i] * a[i].toDouble(); bb += b[i + lag] * b[i + lag].toDouble() }
            best = maxOf(best, ab / sqrt(aa * bb + 1))
        }
        return best
    }

    private fun List<ShortArray>.join() = flatMap { it.asIterable() }.toShortArray()

    private fun roundTrip(pitch: Int, bitrate: Int): Double {
        val input = speech(100, pitch)
        OpusEncoder().use { e -> OpusDecoder().use { d ->
            e.configure(bitrate, 0)
            val out = input.map { f -> ShortArray(VoiceFormat.FRAME_SAMPLES).also { assertTrue(d.decode(e.encode(f), it)) } }
            return correlation(input.drop(10).join(), out.drop(10).join())
        } }
    }

    /** Pitched above the codec's own speech high-pass, whose phase shift would hide the comparison. */
    @Test fun `round trip keeps the waveform`() {
        val c = roundTrip(400, 24_000)
        assertTrue("correlation $c", c > 0.95)
    }

    @Test fun `bitrate setting is honoured`() {
        fun size(bitrate: Int) = OpusEncoder().use { e ->
            e.configure(bitrate, 5)
            speech(200).sumOf { e.encode(it).size } * 8 / 4
        }
        val low = size(12_000); val high = size(32_000)
        assertTrue("low $low", low in 8_000..14_500)
        assertTrue("high $high", high in 22_000..36_000)
    }

    @Test fun `loss through the jitter buffer stays audible`() {
        val random = Random(4)
        val input = speech(400)
        val jitter = JitterBuffer()
        val out = ArrayList<ShortArray>()
        var fec = 0; var conceal = 0
        OpusEncoder().use { e -> OpusDecoder().use { d ->
            e.configure(24_000, 20)
            input.forEachIndexed { i, f ->
                val p = e.encode(f)
                if (random.nextInt(100) >= 15) jitter.push(1, i.toLong(), false, p, i * 20L)
                val pcm = ShortArray(VoiceFormat.FRAME_SAMPLES)
                when (val n = jitter.pull(i * 20L)) {
                    is JitterBuffer.Pull.Frame -> d.decode(n.payload, pcm)
                    is JitterBuffer.Pull.Fec -> { fec++; d.recover(n.next, pcm) }
                    JitterBuffer.Pull.Conceal -> { conceal++; d.conceal(pcm) }
                    else -> return@forEachIndexed
                }
                out += pcm
            }
        } }
        assertTrue("fec $fec conceal $conceal", fec > conceal && fec > 20)
        assertTrue(out.size > 380)
        assertEquals(Level.dbfs(input.join()), Level.dbfs(out.join()), 2.5)
    }

    @Test fun `corrupt packets are survived`() {
        val r = Random(2)
        OpusDecoder().use { d ->
            val pcm = ShortArray(VoiceFormat.FRAME_SAMPLES)
            repeat(5_000) { d.decode(ByteArray(1 + r.nextInt(300)).also(r::nextBytes), pcm) }
        }
        assertTrue(Opus.version.contains("1.4"))
    }
}
