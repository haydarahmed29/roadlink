package app.roadlink.core

import app.roadlink.core.audio.*
import app.roadlink.core.audio.JitterBuffer.Pull
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class AudioTest {
    private fun frame(i: Int) = byteArrayOf(i.toByte())
    private fun tone(hz: Double, amp: Double, n: Int = 3200) =
        ShortArray(n) { (sin(2 * PI * hz * it / 16000) * amp * 32767).toInt().toShort() }

    @Test fun `plays in order despite reordering`() {
        val j = JitterBuffer()
        listOf(0, 2, 1, 3).forEach { j.push(1, it.toLong(), false, frame(it), it * 20L) }
        val out = List(4) { (j.pull(80) as Pull.Frame).payload[0].toInt() }
        assertEquals(listOf(0, 1, 2, 3), out)
    }

    @Test fun `single loss is recovered from the next packet`() {
        val j = JitterBuffer()
        listOf(0, 1, 3, 4).forEach { j.push(1, it.toLong(), false, frame(it), it * 20L) }
        j.pull(80); j.pull(80)
        assertEquals(3, (j.pull(80) as Pull.Fec).next[0].toInt())
        assertEquals(3, (j.pull(80) as Pull.Frame).payload[0].toInt())
    }

    @Test fun `double loss conceals then recovers`() {
        val j = JitterBuffer()
        listOf(0, 1, 4).forEach { j.push(1, it.toLong(), false, frame(it), it * 20L) }
        j.pull(0); j.pull(0)
        assertTrue(j.pull(0) is Pull.Conceal)
        assertTrue(j.pull(0) is Pull.Fec)
        assertTrue(j.pull(0) is Pull.Frame)
    }

    @Test fun `starvation rebuffers and the end of a turn drains`() {
        val j = JitterBuffer()
        j.push(1, 0, false, frame(0), 0); j.push(1, 1, false, frame(1), 20)
        j.pull(20); j.pull(40)
        repeat(5) { assertTrue(j.pull(60) is Pull.Conceal) }
        assertTrue(j.pull(180) is Pull.Silence)
        j.push(1, 9, false, frame(9), 200); j.push(1, 10, true, frame(10), 220)
        assertEquals(9, (j.pull(220) as Pull.Frame).payload[0].toInt())
        assertEquals(10, (j.pull(240) as Pull.Frame).payload[0].toInt())
        assertTrue(j.pull(260) is Pull.Silence)
        j.push(2, 11, false, frame(11), 300)
        assertTrue(j.pull(300) is Pull.Silence)
        assertEquals(11, (j.pull(360) as Pull.Frame).payload[0].toInt())
    }

    @Test fun `depth grows with jitter and stays bounded`() {
        val j = JitterBuffer()
        assertEquals(2, j.targetDepth)
        repeat(200) { j.push(1, it.toLong(), false, frame(it), it * 20L + if (it % 2 == 0) 60 else 0); j.pull(it * 20L) }
        assertTrue(j.targetDepth in 4..12)
        assertTrue(j.depth <= 24)
    }

    @Test fun `high pass removes rumble and keeps speech`() {
        val rumble = tone(40.0, 0.5); val speech = tone(1000.0, 0.5)
        val r0 = Level.dbfs(rumble); val s0 = Level.dbfs(speech)
        HighPassFilter(140.0).process(rumble); HighPassFilter(140.0).process(speech)
        assertTrue(r0 - Level.dbfs(rumble) > 15)
        assertTrue(s0 - Level.dbfs(speech) < 1)
    }

    @Test fun `gain boosts without wrapping`() {
        val g = SoftGain().apply { setDecibels(20f) }
        val quiet = tone(500.0, 0.02); val before = Level.dbfs(quiet)
        g.process(quiet)
        assertEquals(20.0, Level.dbfs(quiet) - before, 0.5)
        val loud = tone(500.0, 0.9); val ref = loud.copyOf()
        g.process(loud)
        loud.indices.forEach { if (Math.abs(ref[it].toInt()) > 100) assertTrue(ref[it] * loud[it].toLong() > 0) }
    }

    @Test fun `vad opens on speech and ignores steady noise`() {
        val v = VoiceActivityDetector()
        repeat(200) { v.process(-42.0) }
        assertFalse(v.isActive)
        v.process(-20.0)
        assertFalse("one click must not key the radio", v.isActive)
        v.process(-20.0)
        assertTrue(v.isActive)
        repeat(39) { v.process(-45.0) }
        assertTrue(v.isActive)
        v.process(-45.0)
        assertFalse(v.isActive)
    }

    @Test fun `bitrate backs off fast and recovers slowly`() {
        val a = AdaptiveBitrate()
        assertEquals(24_000, a.current.bitrate)
        a.onReport(20); a.onReport(20)
        assertEquals(16_000, a.current.bitrate)
        a.onReport(20)
        assertEquals(12_000, a.current.bitrate)
        repeat(4) { a.onReport(0) }
        assertEquals(12_000, a.current.bitrate)
        a.onReport(0)
        assertEquals(16_000, a.current.bitrate)
    }
}
