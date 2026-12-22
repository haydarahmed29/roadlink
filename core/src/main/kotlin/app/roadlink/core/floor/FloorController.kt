package app.roadlink.core.floor

import app.roadlink.core.wire.PeerId

/**
 * Distributed floor control. There is no arbiter, so nobody's departure can block the channel.
 *
 * Each talk spurt is a claim `(turn, peer)` where `turn` is a Lamport counter. A member that
 * believes the floor is free claims `highest turn seen + 1` and starts talking at once. When two
 * claims collide, every member independently keeps the lower `(turn, peer)` pair, so all of them
 * settle on the same talker and the other one is told to stop.
 */
class FloorController(
    private val self: PeerId,
    private val silenceTimeoutMs: Long = 1_000,
) {
    data class Claim(val peer: PeerId, val turn: Int)

    sealed interface Change {
        data class Granted(val turn: Int) : Change
        data class Talking(val peer: PeerId) : Change
        /** This device lost a collision and must stop transmitting. */
        data class Preempted(val by: PeerId) : Change
        data object Idle : Change
    }

    var holder: Claim? = null
        private set(value) {
            field = value
            if (value != null) latest = value
        }
    private var latest: Claim? = null
    private var lastHeard = 0L
    private var highestTurn = 0
    private val finished = HashMap<PeerId, Int>()

    val isSelfTalking: Boolean get() = holder?.peer == self

    /** Returns null when somebody else is talking. */
    fun request(now: Long): Change.Granted? {
        tick(now)
        holder?.let { return if (it.peer == self) Change.Granted(it.turn) else null }
        val claim = Claim(self, ++highestTurn)
        holder = claim
        lastHeard = now
        return Change.Granted(claim.turn)
    }

    fun release(): Change? {
        val claim = holder?.takeIf { it.peer == self } ?: return null
        finished[self] = claim.turn
        holder = null
        return Change.Idle
    }

    /** A floor claim or a voice packet from [peer]. Both carry the turn, so a lost claim heals itself. */
    fun onActivity(peer: PeerId, turn: Int, now: Long): Change? {
        // A member could otherwise exhaust the counter for everyone with one absurd value.
        if (turn <= 0 || turn > highestTurn + MAX_TURN_JUMP) return null
        if (turn > highestTurn) highestTurn = turn
        if (turn <= (finished[peer] ?: 0)) return null
        val incoming = Claim(peer, turn)
        val current = holder
        if (current == null || current.peer == peer) {
            holder = incoming
            lastHeard = now
            return if (current == null) Change.Talking(peer) else null
        }
        if (!incoming.beats(current)) return null
        holder = incoming
        lastHeard = now
        return if (current.peer == self) {
            finished[self] = current.turn
            Change.Preempted(peer)
        } else Change.Talking(peer)
    }

    fun onRelease(peer: PeerId, turn: Int): Change? {
        if (turn > (finished[peer] ?: 0)) finished[peer] = turn
        val current = holder ?: return null
        if (current.peer != peer || current.turn > turn) return null
        holder = null
        return Change.Idle
    }

    fun onPeerGone(peer: PeerId): Change? {
        finished.remove(peer)
        if (holder?.peer != peer) return null
        holder = null
        return Change.Idle
    }

    /**
     * Whether voice from this turn should be played. The release can overtake the last voice
     * packets, so the turn that just ended stays audible until somebody else starts.
     */
    fun isAudible(peer: PeerId, turn: Int): Boolean = (holder ?: latest) == Claim(peer, turn)

    fun tick(now: Long): Change? {
        val current = holder ?: return null
        if (current.peer == self || now - lastHeard < silenceTimeoutMs) return null
        holder = null
        return Change.Idle
    }

    private fun Claim.beats(other: Claim) = turn < other.turn || (turn == other.turn && peer < other.peer)

    private companion object { const val MAX_TURN_JUMP = 1_000_000 }
}
