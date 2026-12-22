package app.roadlink.core

import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.mesh.*
import app.roadlink.core.wire.PeerId
import app.roadlink.core.wire.RejectReason
import app.roadlink.core.wire.Wire
import java.net.InetSocketAddress
import java.util.PriorityQueue
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/** A simulated network with loss, delay and partitions, driving real engines in virtual time. */
class SimNet(seed: Long = 1) {
    class Delivery(val at: Long, val order: Long, val to: Node, val from: Endpoint, val data: ByteArray)

    val random = Random(seed)
    val nodes = ArrayList<Node>()
    var now = 0L
    var loss = 0.0
    var maxDelay = 5
    val blocked = HashSet<Pair<Node, Node>>()
    val captured = ArrayList<Pair<Node, ByteArray>>()
    private var order = 0L
    private val queue = PriorityQueue<Delivery>(compareBy({ it.at }, { it.order }))

    inner class Node(val index: Int, id: Long, val keys: ChannelKeys, name: String, config: MeshConfig) {
        val address = InetSocketAddress("10.0.0.${index + 1}", 47630)
        val endpoint = Endpoint.Udp("wlan0", LinkKind.LAN, address)
        /** The local interface this node currently receives on. */
        var link = "wlan0" to LinkKind.LAN
        val events = ArrayList<MeshEvent>()
        var up = true
        val engine = MeshEngine(PeerId(id), name, keys, ::transmit, { events.add(it) }, config)
        val voices get() = events.filterIsInstance<MeshEvent.Voice>()
        fun peer(other: Node) = engine.snapshot().peers.firstOrNull { it.id == other.engine.self }

        private fun transmit(to: Endpoint, data: ByteArray) {
            captured.add(this to data)
            val target = nodes.firstOrNull { it.address == (to as Endpoint.Udp).address } ?: return
            if (!up || !target.up || (this to target) in blocked || random.nextDouble() < loss) return
            queue.add(Delivery(now + 1 + random.nextInt(maxDelay), order++, target, endpoint.copy(linkId = target.link.first, kind = target.link.second), data))
        }
    }

    fun node(id: Long, keys: ChannelKeys, name: String = "N$id", config: MeshConfig = MeshConfig()) =
        Node(nodes.size, id, keys, name, config).also(nodes::add)

    fun block(a: Node, b: Node) { blocked += a to b; blocked += b to a }
    fun unblock(a: Node, b: Node) { blocked -= a to b; blocked -= b to a }

    fun run(ms: Long, each: (Long) -> Unit = {}) {
        val end = now + ms
        while (now < end) {
            now++
            while (queue.isNotEmpty() && queue.peek().at <= now) {
                queue.poll().let { if (it.to.up) it.to.engine.onPacket(it.data, it.from, now) }
            }
            if (now % 50 == 0L) nodes.filter { it.up }.forEach { it.engine.tick(now) }
            each(now)
        }
    }

    fun introduceAll() = nodes.forEach { a -> nodes.forEach { b -> if (a !== b) a.engine.addCandidate(b.endpoint, b.engine.self, now) } }
}

class MeshTest {
    private val code = RoomCode.generate()
    private val keys = ChannelKeys.derive(code, "", 10)

    private fun mesh(n: Int, seed: Long = 1, config: MeshConfig = MeshConfig()) = SimNet(seed).apply {
        repeat(n) { node(it + 1L, keys, config = config) }
        introduceAll()
        run(3_000)
    }

    private fun SimNet.Node.say(net: SimNet, frames: Int): Boolean {
        if (!engine.requestFloor(net.now)) return false
        repeat(frames) { i ->
            engine.sendVoice(byteArrayOf(i.toByte()), last = i == frames - 1)
            net.run(20)
        }
        return true
    }

    @Test fun `eight members form a full mesh and hear one talker`() {
        val net = mesh(8)
        net.nodes.forEach { assertEquals(7, it.engine.snapshot().connected.size) }
        assertTrue(net.nodes[3].say(net, 50))
        net.run(100)
        net.nodes.filter { it.index != 3 }.forEach { n ->
            assertEquals(50, n.voices.size)
            assertTrue(n.voices.all { it.peer == net.nodes[3].engine.self })
            assertTrue(n.voices.last().last)
            assertNull(n.engine.snapshot().talker)
        }
    }

    @Test fun `one side knowing the other is enough`() {
        val net = SimNet()
        val host = net.node(1, keys); val client = net.node(2, keys)
        client.engine.addCandidate(host.endpoint, null, 0, pinned = true)
        net.run(1_500)
        assertEquals("N2", host.peer(client)?.name)
        assertEquals("N1", client.peer(host)?.name)
        assertNotNull(client.peer(host)?.rttMs)
    }

    @Test fun `members learn about each other through the roster`() {
        val net = SimNet()
        val host = net.node(1, keys); val b = net.node(2, keys); val c = net.node(3, keys)
        b.engine.addCandidate(host.endpoint, null, 0, pinned = true)
        c.engine.addCandidate(host.endpoint, null, 0, pinned = true)
        net.run(5_000)
        assertEquals(PeerState.CONNECTED, b.peer(c)?.state)
        assertNull(b.peer(c)?.relayedBy)
    }

    @Test fun `members that cannot reach each other talk through a relay, then upgrade`() {
        val net = SimNet()
        val host = net.node(1, keys); val b = net.node(2, keys); val c = net.node(3, keys)
        net.block(b, c)
        b.engine.addCandidate(host.endpoint, null, 0, pinned = true)
        c.engine.addCandidate(host.endpoint, null, 0, pinned = true)
        net.run(12_000)
        assertEquals(host.engine.self, b.peer(c)?.relayedBy)
        assertTrue(b.say(net, 30))
        net.run(100)
        assertEquals(30, c.voices.size)
        assertEquals(30, host.voices.size)
        net.unblock(b, c)
        net.run(20_000)
        assertNull(b.peer(c)?.relayedBy)
        assertEquals(PeerState.CONNECTED, b.peer(c)?.state)
    }

    @Test fun `mesh forms and floor converges under heavy loss`() {
        for (seed in 1L..5L) {
            val net = SimNet(seed).apply { loss = 0.25; maxDelay = 60; repeat(5) { node(it + 1L, keys) }; introduceAll(); run(12_000) }
            net.nodes.forEach { assertEquals("seed $seed", 4, it.engine.snapshot().connected.size) }
            val (a, b) = net.nodes
            assertTrue(a.engine.requestFloor(net.now)); assertTrue(b.engine.requestFloor(net.now))
            net.run(1_500) { if (it % 20 == 0L) { a.engine.sendVoice(byteArrayOf(1), false); b.engine.sendVoice(byteArrayOf(2), false) } }
            assertTrue("seed $seed", a.engine.isTalking)
            assertFalse("seed $seed", b.engine.isTalking)
            net.nodes.drop(1).forEach { assertEquals(a.engine.self, it.engine.snapshot().talker) }
            assertTrue(b.events.any { it is MeshEvent.Preempted })
        }
    }

    @Test fun `loss is measured and reported back to the talker`() {
        val net = mesh(2)
        net.loss = 0.3
        net.nodes[0].say(net, 300)
        val report = net.nodes[0].events.filterIsInstance<MeshEvent.LossReport>()
        assertTrue(report.any { it.worstLossPercent in 15..45 })
        assertTrue(net.nodes[1].peer(net.nodes[0])!!.lossPercent!! in 10..50)
    }

    @Test fun `metrics are null until measured`() {
        val net = mesh(2)
        assertNull(net.nodes[0].peer(net.nodes[1])!!.lossPercent)
        assertNull(net.nodes[0].peer(net.nodes[1])!!.jitterMs)
    }

    @Test fun `outage is detected and heals itself`() {
        val net = mesh(3)
        val (a, b) = net.nodes
        b.up = false
        net.run(10_000)
        assertEquals(PeerState.LOST, a.peer(b)?.state)
        assertTrue(a.events.any { it is MeshEvent.PeerLost })
        b.up = true
        net.run(12_000)
        assertEquals(PeerState.CONNECTED, a.peer(b)?.state)
        assertTrue(b.say(net, 10))
        net.run(100)
        assertEquals(10, a.voices.size)
    }

    @Test fun `talker vanishing frees the floor for others`() {
        val net = mesh(3)
        val (a, b) = net.nodes
        a.engine.requestFloor(net.now)
        repeat(5) { a.engine.sendVoice(byteArrayOf(1), false); net.run(20) }
        assertFalse(b.engine.requestFloor(net.now))
        a.up = false
        net.run(1_300)
        assertTrue(b.engine.requestFloor(net.now))
    }

    @Test fun `leaving is announced and the voice key rotates`() {
        val net = mesh(3)
        val (a, b, c) = net.nodes
        c.engine.leave()
        net.run(200)
        assertNull(a.peer(c))
        assertTrue(a.events.any { it is MeshEvent.PeerLeft })
        val before = net.captured.size
        assertTrue(a.say(net, 10))
        net.run(500)
        val epochs = net.captured.drop(before).filter { it.second[2].toInt() and 0xf == Wire.VOICE }.size
        assertEquals(10, epochs)
        assertEquals(10, b.voices.size)
    }

    @Test fun `wrong password is reported, not silent`() {
        val net = SimNet()
        val a = net.node(1, keys); val b = net.node(2, ChannelKeys.derive(code, "nope", 10))
        net.introduceAll()
        net.run(5_000)
        assertTrue(a.events.contains(MeshEvent.Rejected(RejectReason.BAD_PASSWORD)))
        assertTrue(b.events.contains(MeshEvent.Rejected(RejectReason.BAD_PASSWORD)))
        assertTrue(a.engine.snapshot().peers.isEmpty())
    }

    @Test fun `other channels are invisible to each other`() {
        val net = SimNet()
        val a = net.node(1, keys); net.node(2, ChannelKeys.derive(RoomCode.generate(), "", 10))
        net.introduceAll()
        net.run(5_000)
        assertTrue(a.engine.snapshot().peers.isEmpty())
        assertTrue(a.events.none { it is MeshEvent.Rejected })
        assertTrue(a.events.any { it is MeshEvent.HandshakeTimeout })
    }

    @Test fun `a full room refuses the next member`() {
        val net = mesh(3, config = MeshConfig(maxParticipants = 3))
        val late = net.node(9, keys, config = MeshConfig(maxParticipants = 3))
        late.engine.addCandidate(net.nodes[0].endpoint, null, net.now)
        net.run(3_000)
        assertTrue(late.events.contains(MeshEvent.Rejected(RejectReason.ROOM_FULL)))
        assertEquals(2, net.nodes[0].engine.snapshot().connected.size)
    }

    @Test fun `replaying captured traffic changes nothing`() {
        val net = mesh(2)
        val (a, b) = net.nodes
        a.say(net, 10); net.run(200)
        val old = net.captured.filter { it.first === a }.map { it.second }
        val voices = b.voices.size; val events = b.events.size
        old.forEach { b.engine.onPacket(it, a.endpoint, net.now) }
        net.run(500)
        assertEquals(voices, b.voices.size)
        assertEquals(events, b.events.size)
        assertTrue(a.say(net, 5)); net.run(100)
        assertEquals(voices + 5, b.voices.size)
    }

    @Test fun `sessions rekey without interrupting voice`() {
        val net = mesh(2, config = MeshConfig(rekeyAfterMs = 4_000))
        val (a, b) = net.nodes
        val before = net.captured.count { it.second[2].toInt() and 0xf == Wire.HELLO_ACK }
        assertTrue(a.say(net, 600))
        net.run(200)
        assertTrue(net.captured.count { it.second[2].toInt() and 0xf == Wire.HELLO_ACK } > before)
        assertEquals(600, b.voices.size)
    }

    @Test fun `sixteen members work when the limit is raised`() {
        val net = mesh(16, config = MeshConfig(maxParticipants = 16))
        net.run(4_000)
        net.nodes.forEach { assertEquals(15, it.engine.snapshot().connected.size) }
    }

    @Test fun `removing a link moves to another candidate`() {
        val net = mesh(2)
        val (a, b) = net.nodes
        a.link = "p2p0" to LinkKind.WIFI_DIRECT
        a.engine.removeLink("wlan0")
        a.engine.addCandidate(b.endpoint.copy(linkId = "p2p0", kind = LinkKind.WIFI_DIRECT), b.engine.self, net.now)
        net.run(6_000)
        assertEquals(LinkKind.WIFI_DIRECT, a.peer(b)?.kind)
        assertEquals(PeerState.CONNECTED, a.peer(b)?.state)
    }

    @Test fun `rename propagates`() {
        val net = mesh(2)
        net.nodes[0].engine.rename("Sari", net.now)
        net.run(300)
        assertEquals("Sari", net.nodes[1].peer(net.nodes[0])?.name)
    }
}
