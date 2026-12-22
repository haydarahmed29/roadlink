package app.roadlink.core

import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.mesh.*
import app.roadlink.core.wire.PeerId
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real sockets, real threads, real clock: the production node and transport on loopback. */
class UdpIntegrationTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val rigs = ArrayList<Rig>()

    private inner class Rig(id: Long, keys: ChannelKeys) {
        val events = CopyOnWriteArrayList<MeshEvent>()
        val node = MeshNode(PeerId(id), "Rider $id", keys) { events.add(it) }
        val udp = UdpTransport(node::receive)
        val link = udp.openLink("lo", LinkKind.LAN, loopback, preferredPort = 0)
        val endpoint = Endpoint.Udp("lo", LinkKind.LAN, InetSocketAddress(loopback, link.port))
        init { node.attach(udp); rigs.add(this) }
    }

    @After fun close() = rigs.forEach { it.node.shutdown() }

    private fun await(what: String, ms: Long = 8_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("Timed out: $what")
            Thread.sleep(10)
        }
    }

    @Test fun `four nodes connect through one host, talk, reconnect and leave`() {
        val keys = ChannelKeys.derive(RoomCode.generate(), "touring", 10)
        val all = List(4) { Rig(it + 1L, keys) }
        val host = all[0]
        all.drop(1).forEach { it.node.addCandidate(host.endpoint, null, pinned = true) }
        await("full mesh") { all.all { it.node.snapshot.value.connected.size == 3 } }

        assertTrue(all[1].node.requestFloor())
        await("floor seen") { all[2].node.snapshot.value.talker == PeerId(2) }
        assertFalse(all[2].node.requestFloor())
        repeat(50) { all[1].node.sendVoice(ByteArray(60) { b -> b.toByte() }, it == 49); Thread.sleep(4) }
        await("voice everywhere") { listOf(0, 2, 3).all { i -> all[i].events.count { it is MeshEvent.Voice } == 50 } }

        // The host's socket dies and comes back on another port, as after a Wi-Fi drop.
        host.udp.closeLink("lo"); host.node.removeLink("lo")
        host.udp.openLink("lo", LinkKind.LAN, loopback, 0)
        host.node.addCandidate(all[1].endpoint, PeerId(2))
        await("host back", 12_000) { host.node.snapshot.value.connected.size == 3 }

        all[3].node.shutdown()
        await("leave announced") { all[1].events.any { it is MeshEvent.PeerLeft } }
        await("snapshot updated") { all[1].node.snapshot.value.connected.size == 2 }
    }
}
