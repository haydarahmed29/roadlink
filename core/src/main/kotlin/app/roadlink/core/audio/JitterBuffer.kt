package app.roadlink.core.audio

import java.util.TreeMap

/**
 * Adaptive playout buffer for one talker. The playback thread calls [pull] every 20 ms.
 * Depth follows measured jitter; when packets are missing the buffer asks the decoder to use
 * the next packet's in-band FEC, then to conceal.
 */
class JitterBuffer(
    private val frameMs: Int = 20,
    private val minDepth: Int = 2,
    private val maxDepth: Int = 12,
) {
    sealed interface Pull {
        class Frame(val payload: ByteArray) : Pull
        /** Recover the missing frame from the redundancy inside [next]. */
        class Fec(val next: ByteArray) : Pull
        data object Conceal : Pull
        /** Still filling, or nothing to play. */
        data object Silence : Pull
        data object EndOfTurn : Pull
    }

    private class Entry(val payload: ByteArray, val last: Boolean)

    private val frames = TreeMap<Long, Entry>()
    private var nextSeq = -1L
    private var playing = false
    private var turn = 0
    private var concealed = 0
    private var firstArrival = 0L

    private var jitter = 0.0
    private var lastTransit = Double.NaN
    val jitterMs: Double get() = jitter

    val targetDepth: Int
        get() = (Math.ceil(jitter * 2.5 / frameMs).toInt() + 1).coerceIn(minDepth, maxDepth)
    val depth: Int get() = frames.size

    @Synchronized
    fun push(turn: Int, seq: Long, last: Boolean, payload: ByteArray, now: Long) {
        if (turn != this.turn) {
            reset()
            this.turn = turn
            firstArrival = now
        }
        val transit = now - seq.toDouble() * frameMs
        if (!lastTransit.isNaN()) jitter += (Math.abs(transit - lastTransit) - jitter) / 16.0
        lastTransit = transit
        if (nextSeq >= 0 && seq < nextSeq) return
        frames[seq] = Entry(payload, last)
        while (frames.size > maxDepth * 2) nextSeq = frames.pollFirstEntry().key + 1
    }

    @Synchronized
    fun pull(now: Long): Pull {
        if (!playing) {
            if (frames.isEmpty()) return Pull.Silence
            val filled = frames.size >= targetDepth || frames.lastEntry().value.last ||
                now - firstArrival >= (targetDepth + 1L) * frameMs
            if (!filled) return Pull.Silence
            playing = true
            nextSeq = frames.firstKey()
        }
        // Latency crept up after a stall: skip one frame at a time until it is back on target.
        if (frames.size > targetDepth + 4) nextSeq = frames.pollFirstEntry().key + 1

        val entry = frames.remove(nextSeq)
        if (entry != null) {
            nextSeq++
            concealed = 0
            if (entry.last) {
                finish()
                return if (entry.payload.isEmpty()) Pull.EndOfTurn else Pull.Frame(entry.payload)
            }
            return Pull.Frame(entry.payload)
        }
        if (++concealed > MAX_CONCEAL) {
            // Starved. Rebuffer instead of limping along one packet at a time.
            playing = false
            concealed = 0
            firstArrival = now
            return Pull.Silence
        }
        nextSeq++
        val next = frames[nextSeq]
        return if (next != null && next.payload.isNotEmpty()) Pull.Fec(next.payload) else Pull.Conceal
    }

    @Synchronized
    fun reset() {
        frames.clear()
        nextSeq = -1
        playing = false
        concealed = 0
        lastTransit = Double.NaN
    }

    private fun finish() {
        frames.clear()
        playing = false
        concealed = 0
    }

    private companion object { const val MAX_CONCEAL = 5 }
}
