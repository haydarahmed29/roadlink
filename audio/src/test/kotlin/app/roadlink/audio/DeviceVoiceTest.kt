package app.roadlink.audio

import app.roadlink.core.audio.VoiceFormat
import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.mesh.Endpoint
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.MeshEvent
import app.roadlink.core.mesh.MeshNode
import app.roadlink.core.mesh.UdpTransport
import app.roadlink.core.wire.PeerId
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Talks to the installed app on an emulator or phone, in both directions. Skipped unless
 * -Proadlink.room=<code> is given; docs/TESTING.md has the steps.
 */
class DeviceVoiceTest {
    @Test fun `exchange voice with a running app`() {
        val room = System.getProperty("roadlink.room")
        assumeTrue("no device given", room != null)
        val target = System.getProperty("roadlink.host") ?: "127.0.0.1"
        val keys = ChannelKeys.derive(RoomCode.parse(room)!!, "")
        val events = CopyOnWriteArrayList<MeshEvent>()
        val node = MeshNode(PeerId(SecureRandom().nextLong()), "Test bench", keys) { events.add(it) }
        val udp = UdpTransport(node::receive)
        node.attach(udp)
        try {
            val local = InetAddress.getByName(if (target == "127.0.0.1") target else "0.0.0.0")
            udp.openLink("bench", LinkKind.LAN, local, 0)
            node.addCandidate(Endpoint.Udp("bench", LinkKind.LAN, InetSocketAddress(target, UdpTransport.PORT)), null, pinned = true)
            await("connection", 60) { node.snapshot.value.connected.isNotEmpty() }
            println("CONNECTED to ${node.snapshot.value.connected.map { it.name }}")

            assertTrue("floor", node.requestFloor())
            OpusEncoder().use { encoder ->
                encoder.configure(24_000, 5)
                val start = System.nanoTime()
                repeat(FRAMES) { f ->
                    node.sendVoice(encoder.encode(tone(f)), f == FRAMES - 1)
                    val due = start + (f + 1) * VoiceFormat.FRAME_MS * 1_000_000L
                    Thread.sleep(((due - System.nanoTime()) / 1_000_000).coerceAtLeast(0))
                }
            }
            node.releaseFloor()
            println("SENT $FRAMES frames; now hold the talk button on the device")

            await("voice from the device", 120) { events.count { it is MeshEvent.Voice } >= 25 }
            await("end of transmission", 60) { events.any { it is MeshEvent.Voice && it.last } }
            val voice = events.filterIsInstance<MeshEvent.Voice>()
            OpusDecoder().use { decoder ->
                voice.forEach { v ->
                    if (v.payload.isNotEmpty()) assertTrue(decoder.decode(v.payload, ShortArray(VoiceFormat.FRAME_SAMPLES)))
                }
            }
            println("RECEIVED ${voice.size} frames, all decoded")
        } finally {
            node.shutdown()
        }
    }

    private fun tone(frame: Int) = ShortArray(VoiceFormat.FRAME_SAMPLES) { i ->
        (8000 * sin(2 * PI * 440 * (frame * VoiceFormat.FRAME_SAMPLES + i) / 16000)).toInt().toShort()
    }

    private fun await(what: String, seconds: Int, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.nanoTime() < end)
            Thread.sleep(20)
        }
    }

    private companion object { const val FRAMES = 1_000 }
}
