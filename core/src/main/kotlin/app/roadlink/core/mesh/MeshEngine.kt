package app.roadlink.core.mesh

import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.crypto.Ecdh
import app.roadlink.core.crypto.ReplayWindow
import app.roadlink.core.floor.FloorController
import app.roadlink.core.wire.Control
import app.roadlink.core.wire.Hello
import app.roadlink.core.wire.HelloAck
import app.roadlink.core.wire.PeerId
import app.roadlink.core.wire.Reject
import app.roadlink.core.wire.RejectReason
import app.roadlink.core.wire.Relay
import app.roadlink.core.wire.VoiceOpener
import app.roadlink.core.wire.VoiceSealer
import app.roadlink.core.wire.Wire
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.SecureRandom

/**
 * The full-mesh session protocol as a deterministic state machine: packets, commands and time go
 * in; packets and [MeshEvent]s come out. It owns no threads or sockets and is not thread safe.
 */
class MeshEngine(
    val self: PeerId,
    private var selfName: String,
    private val keys: ChannelKeys,
    private val send: (Endpoint, ByteArray) -> Unit,
    private val emit: (MeshEvent) -> Unit,
    private val config: MeshConfig = MeshConfig(),
    private val random: SecureRandom = SecureRandom(),
) {
    private class Outgoing(val message: Control, var lastSent: Long, var tries: Int)

    private inner class Peer(val id: PeerId) {
        var name = ""
        var announced = false
        val sessions = ArrayDeque<Session>()
        var current: Session? = null
        var path: Path? = null
        var lastHeard = 0L
        var lastDirect = 0L
        var lastOnPath = 0L
        var lost = false
        var lastPing = 0L
        var rtt: Int? = null
        val outbox = LinkedHashMap<Int, Outgoing>()
        var nextMessageId = 1
        val voice = ArrayDeque<Pair<VoiceOpener, ReplayWindow>>()
        val stats = ReceptionStats()
        var reportedLoss: Int? = null
        var reportedAt = 0L
        var answeredHello: Pair<ByteArray, ByteArray>? = null

        val live get() = current != null && !lost
    }

    /** A place where a member might be. [peer] is null until somebody answers. */
    private class Candidate(val path: Path, var peer: PeerId?, var pinned: Boolean, var refreshedAt: Long) {
        var attempt: Attempt? = null
        var nextTry = 0L
        var backoff = MIN_BACKOFF
        var failures = 0
    }

    /** A relay reaches many members, so relayed candidates are told apart by [target]. */
    private data class CandidateKey(val path: Path, val target: PeerId?)

    private class Attempt(val pair: KeyPair, val hello: Hello, var lastSent: Long, var tries: Int = 1)

    private val peers = LinkedHashMap<PeerId, Peer>()
    private val candidates = LinkedHashMap<CandidateKey, Candidate>()
    private val floor = FloorController(self)
    private var sealer = newSealer()
    private var rotateKey = false
    private var lastRoster = 0L
    private var lastLossReport = 0L
    private var handshakeBudget = HANDSHAKE_BURST
    private var lastBudget = 0L
    private var releaseRepeats = 0
    private var releasedTurn = 0

    val isTalking get() = floor.isSelfTalking

    // region Commands

    fun addCandidate(endpoint: Endpoint, peer: PeerId?, now: Long, pinned: Boolean = false) {
        if (peer == self) return
        addCandidate(Path.Direct(endpoint), peer, now, pinned)
    }

    private fun addCandidate(path: Path, peer: PeerId?, now: Long, pinned: Boolean, delay: Long = 0) {
        val c = candidates.getOrPut(CandidateKey(path, peer.takeIf { path is Path.Via })) {
            Candidate(path, peer, pinned, now).also { it.nextTry = now + delay }
        }
        c.refreshedAt = now
        c.pinned = c.pinned || pinned
        if (peer != null && c.peer != peer) {
            c.peer = peer
            c.attempt = null
            c.nextTry = now
            c.backoff = MIN_BACKOFF
        }
    }

    /** Retry everything immediately, for example after the network changed or the user asked. */
    fun reconnectNow(now: Long) = candidates.values.forEach {
        it.attempt = null
        it.nextTry = now
        it.backoff = MIN_BACKOFF
    }

    fun removeLink(linkId: String) {
        fun Path?.usesLink() = this is Path.Direct && endpoint.linkId == linkId
        candidates.keys.removeAll { it.path.usesLink() }
        peers.values.filter { it.path.usesLink() }.forEach { it.path = null }
    }

    fun rename(name: String, now: Long) {
        selfName = name
        peers.values.filter { it.live }.forEach { reliable(it, Control.Profile(name), now) }
    }

    fun requestFloor(now: Long): Boolean {
        val grant = floor.request(now) ?: return false
        if (rotateKey) rotate(now)
        releaseRepeats = 0
        broadcast(Control.FloorTake(grant.turn))
        return true
    }

    fun releaseFloor() {
        val turn = floor.holder?.takeIf { it.peer == self }?.turn ?: return
        floor.release()
        releasedTurn = turn
        releaseRepeats = 3
        broadcast(Control.FloorRelease(turn))
    }

    /** Returns false when this device does not hold the floor. */
    fun sendVoice(payload: ByteArray, last: Boolean): Boolean {
        val claim = floor.holder?.takeIf { it.peer == self } ?: return false
        val packet = sealer.seal(claim.turn, last, payload)
        val relayed = HashMap<PeerId, MutableList<PeerId>>()
        for (p in peers.values) {
            if (!p.live) continue
            when (val path = p.path) {
                is Path.Direct -> send(path.endpoint, packet)
                is Path.Via -> relayed.getOrPut(path.relay) { ArrayList() }.add(p.id)
                null -> Unit
            }
        }
        for ((relay, destinations) in relayed) {
            val ep = directEndpoint(relay) ?: continue
            send(ep, Relay(self, false, destinations, packet).encode(keys.relayKey))
        }
        if (last) releaseFloor()
        return true
    }

    fun leave() {
        repeat(2) { broadcast(Control.Bye) }
        peers.clear()
        candidates.clear()
    }

    fun snapshot() = MeshSnapshot(
        peers = peers.values.filter { it.announced }.map { p ->
            val path = p.path
            PeerInfo(
                id = p.id,
                name = p.name,
                state = when {
                    p.lost -> PeerState.LOST
                    clock - p.lastHeard > config.weakAfterMs -> PeerState.WEAK
                    else -> PeerState.CONNECTED
                },
                kind = when (path) {
                    is Path.Direct -> path.endpoint.kind
                    is Path.Via -> directEndpoint(path.relay)?.kind ?: LinkKind.LAN
                    null -> LinkKind.LAN
                },
                relayedBy = (path as? Path.Via)?.relay,
                rttMs = p.rtt,
                jitterMs = p.stats.jitterMs,
                lossPercent = p.stats.lossPercent,
            )
        },
        talker = floor.holder?.peer,
        bitrateLossPercent = worstReportedLoss(),
    )

    // endregion

    private var clock = 0L

    fun tick(now: Long) {
        clock = now
        if (now - lastBudget >= 1_000) {
            handshakeBudget = HANDSHAKE_BURST
            lastBudget = now
        }
        if (floor.tick(now) != null) emit(MeshEvent.TalkStopped)
        if (releaseRepeats > 0) {
            releaseRepeats--
            broadcast(Control.FloorRelease(releasedTurn))
        }
        peers.values.toList().forEach { tickPeer(it, now) }
        candidates.values.toList().forEach { tickCandidate(it, now) }
        if (now - lastRoster >= ROSTER_INTERVAL) {
            lastRoster = now
            sendRoster()
        }
        if (floor.isSelfTalking && now - lastLossReport >= 1_000) {
            lastLossReport = now
            worstReportedLoss()?.let { emit(MeshEvent.LossReport(it)) }
        }
    }

    private fun tickPeer(p: Peer, now: Long) {
        if (!p.announced && p.current == null && now - p.lastHeard > 10_000) {
            peers.remove(p.id)
            return
        }
        if (p.current == null) return
        val silent = now - p.lastHeard
        if (!p.lost && silent > config.lostAfterMs) {
            p.lost = true
            p.rtt = null
            p.stats.reset()
            p.outbox.clear()
            gone(p)
            if (p.announced) emit(MeshEvent.PeerLost(p.id, p.name))
            // Try the last path first, then whatever discovery offers.
            p.path?.let { addCandidate(it, p.id, now, pinned = false) }
            candidates.values.filter { it.peer == p.id }.forEach { it.nextTry = now; it.backoff = MIN_BACKOFF }
        }
        if (p.lost) {
            if (silent > config.forgetAfterMs) peers.remove(p.id)
            return
        }
        if (now - p.lastPing >= config.pingIntervalMs) {
            p.lastPing = now
            control(p, Control.Ping(now))
            p.stats.takeReport(now)?.let { control(p, it) }
        }
        val iterator = p.outbox.entries.iterator()
        while (iterator.hasNext()) {
            val (id, o) = iterator.next()
            if (now - o.lastSent < RETRANSMIT) continue
            if (++o.tries > MAX_TRIES) { iterator.remove(); continue }
            o.lastSent = now
            control(p, o.message, id)
        }
    }

    private fun tickCandidate(c: Candidate, now: Long) {
        val known = c.peer?.let(peers::get)
        val direct = c.path is Path.Direct
        val satisfied = when {
            known == null || !known.live || known.path == null -> false
            // Keep probing for a direct route while the peer is only reachable through a relay.
            direct && known.path is Path.Via -> false
            // Both ends may rekey; the offset keeps them from doing it at the same moment.
            known.path == c.path && now - known.current!!.createdAt >
                config.rekeyAfterMs + (if (self < known.id) 0 else 60_000) -> false
            else -> true
        }
        if (satisfied) {
            c.attempt = null
            c.failures = 0
            return
        }
        if (!c.pinned && now - c.refreshedAt > CANDIDATE_TTL) {
            candidates.values.remove(c)
            return
        }
        val a = c.attempt
        if (a == null) {
            if (now < c.nextTry) return
            if (c.path is Path.Via && directEndpoint(c.path.relay) == null) return
            val pair = Ecdh.generate()
            val nonce = ByteArray(Hello.NONCE).also(random::nextBytes)
            val hello = Hello.create(self, keys.tag, nonce, Ecdh.encode(pair), keys.handshakePsk)
            c.attempt = Attempt(pair, hello, now)
            sendOn(c.path, c.peer, hello.raw)
        } else if (now - a.lastSent >= HELLO_RETRY) {
            if (++a.tries > HELLO_TRIES) {
                c.attempt = null
                c.nextTry = now + c.backoff + random.nextInt(250)
                c.backoff = minOf(c.backoff * 2, MAX_BACKOFF)
                if (++c.failures == 2 && direct && known == null) {
                    emit(MeshEvent.HandshakeTimeout((c.path as Path.Direct).endpoint))
                }
            } else {
                a.lastSent = now
                sendOn(c.path, c.peer, a.hello.raw)
            }
        }
    }

    // region Incoming

    fun onPacket(raw: ByteArray, from: Endpoint, now: Long) {
        clock = maxOf(clock, now)
        handle(raw, Path.Direct(from), now)
    }

    private fun handle(raw: ByteArray, path: Path, now: Long) {
        val h = Wire.readHeader(raw) ?: return
        if (h.sender == self) return
        try {
            when (h.type) {
                Wire.HELLO -> onHello(raw, h.sender, path, now)
                Wire.HELLO_ACK -> onHelloAck(raw, h.sender, path, now)
                Wire.REJECT -> onReject(raw, path, now)
                Wire.CONTROL -> onControl(raw, h.sender, path, now)
                Wire.VOICE -> onVoice(raw, h.sender, now)
                Wire.RELAY -> if (path is Path.Direct) onRelay(raw, h, path, now)
            }
        } catch (_: GeneralSecurityException) {
            // Malformed key material from the network: drop the packet.
        }
    }

    private fun onHello(raw: ByteArray, sender: PeerId, path: Path, now: Long) {
        val hello = Hello.parse(raw, sender) ?: return
        if (!hello.tag.contentEquals(keys.tag)) return
        if (!hello.authentic(keys.handshakePsk)) {
            sendOn(path, sender, Reject(hello.nonce, RejectReason.BAD_PASSWORD).encode(self))
            emit(MeshEvent.Rejected(RejectReason.BAD_PASSWORD))
            return
        }
        val known = peers[sender]
        known?.answeredHello?.let { (nonce, reply) ->
            if (nonce.contentEquals(hello.nonce)) {
                sendOn(path, sender, reply)
                return
            }
        }
        if (known?.live != true && peers.values.count { it.live } >= config.maxParticipants - 1) {
            sendOn(path, sender, Reject(hello.nonce, RejectReason.ROOM_FULL).encode(self))
            return
        }
        if (handshakeBudget-- <= 0) return
        val pair = Ecdh.generate()
        val shared = Ecdh.agree(pair, hello.publicKey)
        val ack = HelloAck.create(self, hello, Ecdh.encode(pair), keys.handshakePsk)
        val peer = known ?: Peer(sender).also { peers[sender] = it; it.lastHeard = now }
        peer.addSession(Session.derive(shared, keys.handshakePsk, hello, ack, initiator = false, now))
        peer.answeredHello = hello.nonce to ack.raw
        sendOn(path, sender, ack.raw)
    }

    private fun onHelloAck(raw: ByteArray, sender: PeerId, path: Path, now: Long) {
        val ack = HelloAck.parse(raw, sender) ?: return
        val c = candidates.values.firstOrNull { it.attempt?.hello?.nonce?.contentEquals(ack.helloNonce) == true } ?: return
        val attempt = c.attempt!!
        if (!ack.authentic(keys.handshakePsk, attempt.hello.raw)) return
        val shared = Ecdh.agree(attempt.pair, ack.publicKey)
        val session = Session.derive(shared, keys.handshakePsk, attempt.hello, ack, initiator = true, now)
        c.attempt = null
        c.peer = sender
        c.failures = 0
        c.backoff = MIN_BACKOFF
        val peer = peers.getOrPut(sender) { Peer(sender) }
        peer.addSession(session)
        establish(peer, session, path, now)
        control(peer, Control.Ping(now))
    }

    private fun onReject(raw: ByteArray, path: Path, now: Long) {
        val reject = Reject.parse(raw) ?: return
        val c = candidates.values.firstOrNull { it.attempt?.hello?.nonce?.contentEquals(reject.helloNonce) == true } ?: return
        if (c.path != path) return
        c.attempt = null
        c.nextTry = now + MAX_BACKOFF
        emit(MeshEvent.Rejected(reject.reason))
    }

    private fun onControl(raw: ByteArray, sender: PeerId, path: Path, now: Long) {
        val peer = peers[sender] ?: return
        val id = Session.idOf(raw) ?: return
        val session = peer.sessions.firstOrNull { it.id == id } ?: return
        val (messageId, message) = Control.decode(session.open(raw) ?: return) ?: return
        if (session !== peer.current && !session.confirmed) establish(peer, session, path, now)
        heard(peer, path, now)
        if (messageId != 0) control(peer, Control.Ack(messageId))
        when (message) {
            is Control.Ping -> control(peer, Control.Pong(message.sentAt))
            is Control.Pong -> {
                val sample = (now - message.sentAt).coerceIn(0, 60_000).toInt()
                peer.rtt = peer.rtt?.let { (it * 7 + sample + 4) / 8 } ?: sample
            }
            is Control.Ack -> peer.outbox.remove(message.messageId)
            is Control.Profile -> {
                peer.name = message.name.ifBlank { peer.id.toString().take(4).uppercase() }
                if (!peer.announced) {
                    peer.announced = true
                    emit(MeshEvent.PeerJoined(peer.id, peer.name))
                }
            }
            is Control.SenderKey -> if (peer.voice.none { it.first.epoch == message.epoch }) {
                peer.voice.addFirst(VoiceOpener(message.epoch, message.key) to ReplayWindow())
                while (peer.voice.size > 2) peer.voice.removeLast()
            }
            is Control.Roster -> onRoster(peer, message, now)
            is Control.FloorTake -> onFloor(floor.onActivity(sender, message.turn, now))
            is Control.FloorRelease -> onFloor(floor.onRelease(sender, message.turn))
            is Control.ReceiverReport -> {
                peer.reportedLoss = message.lossPercent
                peer.reportedAt = now
            }
            Control.Bye -> {
                peers.remove(sender)
                candidates.values.removeAll { it.peer == sender }
                gone(peer)
                if (peer.announced) emit(MeshEvent.PeerLeft(peer.id, peer.name))
            }
        }
    }

    private fun onRoster(reporter: Peer, roster: Control.Roster, now: Long) {
        if (reporter.path !is Path.Direct) return
        val link = (reporter.path as Path.Direct).endpoint
        for (m in roster.members) {
            if (m.id == self || m.id == reporter.id) continue
            if (m.address != null && m.port != 0 && link is Endpoint.Udp) {
                val address = InetSocketAddress(InetAddress.getByAddress(m.address), m.port)
                addCandidate(Path.Direct(link.copy(address = address)), m.id, now, pinned = false)
            }
            if (peers[m.id]?.live != true) {
                addCandidate(Path.Via(reporter.id), m.id, now, pinned = false, delay = RELAY_AFTER)
            }
        }
    }

    private fun onVoice(raw: ByteArray, sender: PeerId, now: Long) {
        val peer = peers[sender]?.takeIf { it.live } ?: return
        val epoch = VoiceOpener.epochOf(raw) ?: return
        val (opener, replay) = peer.voice.firstOrNull { it.first.epoch == epoch } ?: return
        val frame = opener.open(raw) ?: return
        if (!replay.accept(frame.seq)) return
        peer.stats.onFrame(frame.turn, frame.seq, now)
        onFloor(floor.onActivity(sender, frame.turn, now))
        if (floor.isAudible(sender, frame.turn)) {
            emit(MeshEvent.Voice(sender, frame.turn, frame.seq, frame.last, frame.payload))
        }
        if (frame.last) onFloor(floor.onRelease(sender, frame.turn))
    }

    private fun onRelay(raw: ByteArray, header: Wire.Header, path: Path.Direct, now: Long) {
        val relay = Relay.parse(raw, header, keys.relayKey) ?: return
        if (self in relay.destinations) {
            val via = peers.values.firstOrNull { (it.path as? Path.Direct)?.endpoint == path.endpoint && it.live } ?: return
            val inner = Wire.readHeader(relay.inner) ?: return
            if (inner.sender == relay.origin && inner.type != Wire.RELAY) handle(relay.inner, Path.Via(via.id), now)
        }
        if (relay.forwarded) return
        for (d in relay.destinations) {
            if (d == self) continue
            val ep = directEndpoint(d) ?: continue
            send(ep, Relay(relay.origin, true, listOf(d), relay.inner).encode(keys.relayKey))
        }
    }

    // endregion

    private fun onFloor(change: FloorController.Change?) {
        when (change) {
            is FloorController.Change.Talking -> emit(MeshEvent.TalkStarted(change.peer))
            is FloorController.Change.Preempted -> {
                emit(MeshEvent.Preempted(change.by))
                emit(MeshEvent.TalkStarted(change.by))
            }
            FloorController.Change.Idle -> emit(MeshEvent.TalkStopped)
            else -> Unit
        }
    }

    private fun establish(peer: Peer, session: Session, path: Path, now: Long) {
        val fresh = !peer.live
        session.confirmed = true
        peer.current = session
        peer.lost = false
        if (fresh) peer.path = path
        heard(peer, path, now)
        if (fresh) {
            reliable(peer, Control.Profile(selfName), now)
            reliable(peer, Control.SenderKey(sealer.epoch, sealer.key), now)
            lastRoster = 0
            if (peer.announced) emit(MeshEvent.PeerJoined(peer.id, peer.name))
        }
    }

    /** Follows a peer that moved, prefers direct paths over relayed ones, and leaves working links alone. */
    private fun heard(peer: Peer, path: Path, now: Long) {
        peer.lastHeard = now
        val old = peer.path
        val directStale = now - peer.lastDirect > config.weakAfterMs
        if (path is Path.Direct) peer.lastDirect = now
        if (old == path) {
            peer.lastOnPath = now
            return
        }
        // The two ends wait different times so they cannot swap links past each other forever.
        val patience = if (self < peer.id) config.weakAfterMs else config.weakAfterMs * 3 / 2
        val adopt = when (path) {
            is Path.Direct -> old !is Path.Direct || old.endpoint.linkId == path.endpoint.linkId ||
                now - peer.lastOnPath > patience
            is Path.Via -> old == null || directStale
        }
        if (!adopt) return
        peer.path = path
        peer.lastOnPath = now
        val newKind = (path as? Path.Direct)?.endpoint?.kind
        val oldKind = (old as? Path.Direct)?.endpoint?.kind
        if (peer.announced && newKind != null && oldKind != null && newKind != oldKind) {
            emit(MeshEvent.PathChanged(peer.id, peer.name, newKind))
        }
    }

    private fun gone(peer: Peer) {
        rotateKey = true
        floor.onPeerGone(peer.id)?.let(::onFloor)
    }

    private fun Peer.addSession(s: Session) {
        sessions.addFirst(s)
        while (sessions.size > MAX_SESSIONS) {
            val victim = sessions.last { it !== current }
            sessions.remove(victim)
        }
    }

    // region Outgoing

    private fun directEndpoint(id: PeerId): Endpoint? =
        peers[id]?.takeIf { it.live }?.let { (it.path as? Path.Direct)?.endpoint }

    private fun sendOn(path: Path, to: PeerId?, packet: ByteArray) = when (path) {
        is Path.Direct -> send(path.endpoint, packet)
        is Path.Via -> if (to != null) sendVia(path.relay, to, packet) else Unit
    }

    private fun sendVia(relay: PeerId, to: PeerId, packet: ByteArray) {
        val ep = directEndpoint(relay) ?: return
        send(ep, Relay(self, false, listOf(to), packet).encode(keys.relayKey))
    }

    private fun control(peer: Peer, message: Control, messageId: Int = 0) {
        val session = peer.current ?: return
        sendOn(peer.path ?: return, peer.id, session.seal(self, Control.encode(messageId, message)))
    }

    private fun reliable(peer: Peer, message: Control, now: Long) {
        val id = peer.nextMessageId
        peer.nextMessageId = if (id >= 0x7fff) 1 else id + 1
        peer.outbox[id] = Outgoing(message, now, 1)
        control(peer, message, id)
    }

    private fun broadcast(message: Control) = peers.values.forEach { if (it.live) control(it, message) }

    private fun sendRoster() {
        val live = peers.values.filter { it.live && it.path is Path.Direct }
        if (live.size < 2) return
        for (target in live) {
            val targetEndpoint = (target.path as Path.Direct).endpoint
            control(target, Control.Roster(live.filter { it !== target }.map { m ->
                val ep = (m.path as Path.Direct).endpoint
                // An address is only useful to somebody on the same local network.
                val udp = (ep as? Endpoint.Udp)?.takeIf { it.linkId == targetEndpoint.linkId }
                Control.Member(m.id, udp?.address?.address?.address, udp?.address?.port ?: 0)
            }))
        }
    }

    private fun worstReportedLoss(): Int? =
        peers.values.filter { it.live && clock - it.reportedAt < 5_000 }.mapNotNull { it.reportedLoss }.maxOrNull()

    private fun newSealer() = VoiceSealer(self, random.nextInt(), ByteArray(32).also(random::nextBytes))

    /** Members that left must not be able to decrypt later transmissions with the key they still hold. */
    private fun rotate(now: Long) {
        rotateKey = false
        sealer = newSealer()
        peers.values.filter { it.live }.forEach { reliable(it, Control.SenderKey(sealer.epoch, sealer.key), now) }
    }

    // endregion

    private companion object {
        const val MIN_BACKOFF = 500L
        const val MAX_BACKOFF = 8_000L
        const val HELLO_RETRY = 400L
        const val HELLO_TRIES = 4
        const val RETRANSMIT = 250L
        const val MAX_TRIES = 24
        const val ROSTER_INTERVAL = 2_000L
        const val RELAY_AFTER = 4_000L
        const val CANDIDATE_TTL = 60_000L
        const val HANDSHAKE_BURST = 24
        const val MAX_SESSIONS = 3
    }
}

/** Loss and interarrival jitter for the voice one peer sends us, measured per RFC 3550. */
internal class ReceptionStats {
    private var turn = 0
    private var firstSeq = 0L
    private var highest = 0L
    private var received = 0
    private var transit = 0L
    private var jitter = 0.0
    private var lastFrameAt = 0L

    var lossPercent: Int? = null
        private set
    var jitterMs: Int? = null
        private set

    fun onFrame(turn: Int, seq: Long, now: Long) {
        val t = now - seq * 20
        if (turn != this.turn) {
            this.turn = turn
            startWindow(seq)
        } else {
            jitter += (Math.abs(t - transit) - jitter) / 16
            jitterMs = Math.round(jitter).toInt()
        }
        transit = t
        received++
        if (seq > highest) highest = seq
        lastFrameAt = now
    }

    /** Closes the measuring window. Null when nothing was received since the last report. */
    fun takeReport(now: Long): Control.ReceiverReport? {
        if (received < 10 || now - lastFrameAt > 2_000) return null
        val expected = (highest - firstSeq + 1).coerceAtLeast(1)
        val loss = ((expected - received).coerceAtLeast(0) * 100 / expected).toInt()
        lossPercent = loss
        startWindow(highest + 1)
        return Control.ReceiverReport(loss, jitterMs ?: 0)
    }

    private fun startWindow(seq: Long) {
        firstSeq = seq
        highest = seq - 1
        received = 0
    }

    fun reset() {
        turn = 0
        received = 0
        lossPercent = null
        jitterMs = null
        jitter = 0.0
    }
}
