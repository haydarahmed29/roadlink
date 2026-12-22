package app.roadlink.core.session

import app.roadlink.core.mesh.LinkKind

enum class LinkMode { AUTO, WIFI_DIRECT, LOCAL_NETWORK, BLUETOOTH }

enum class Problem {
    MIC_PERMISSION, NEARBY_PERMISSION, WIFI_OFF, BLUETOOTH_OFF, BLUETOOTH_PERMISSION, NO_LOCAL_NETWORK, DISCOVERY_FAILED,
    CONNECTION_TIMEOUT, WRONG_PASSWORD, ROOM_FULL, NETWORK_CHANGED, AUDIO_DEVICE_LOST, AUDIO_UNAVAILABLE,
    WIFI_DIRECT_UNSUPPORTED,
}

sealed interface SessionState {
    data object Offline : SessionState
    data object Starting : SessionState
    /** On air and looking for other members. */
    data object Searching : SessionState
    data class Connected(val peers: Int, val kind: LinkKind) : SessionState
    /** Had members, lost all of them, trying to get them back. */
    data object Reconnecting : SessionState
}

sealed interface SessionInput {
    data object Start : SessionInput
    data object Ready : SessionInput
    data class Peers(val connected: Int, val lost: Int, val kind: LinkKind?) : SessionInput
    data object Stop : SessionInput
}

/** Pure transition function, so every path through the connection lifecycle can be tested. */
fun SessionState.reduce(input: SessionInput): SessionState = when (input) {
    SessionInput.Stop -> SessionState.Offline
    SessionInput.Start -> if (this == SessionState.Offline) SessionState.Starting else this
    SessionInput.Ready -> if (this == SessionState.Starting) SessionState.Searching else this
    is SessionInput.Peers -> when (this) {
        SessionState.Offline, SessionState.Starting -> this
        else -> when {
            input.connected > 0 -> SessionState.Connected(input.connected, input.kind ?: LinkKind.LAN)
            // Members that said goodbye are gone for good; members that fell silent may return.
            input.lost > 0 -> SessionState.Reconnecting
            else -> SessionState.Searching
        }
    }
}

/**
 * Decides what the Wi-Fi Direct radio should do in automatic mode. Joining an existing group is
 * tried first. After that every slot picks a role at random with a random length, so phones that
 * started together soon end up with one hosting while another one looks for it.
 */
class WifiDirectPlanner(private val random: java.util.Random = java.util.Random()) {
    enum class Action { NONE, JOIN, HOST }
    enum class Phase { IDLE, JOINING, HOSTING, LINKED }

    var phase = Phase.IDLE
        private set
    private var deadline = 0L

    fun start(now: Long): Action {
        phase = Phase.JOINING
        deadline = now + slot()
        return Action.JOIN
    }

    fun stop() { phase = Phase.IDLE }

    /**
     * @param groupFormed whether the radio reports a Wi-Fi Direct group
     * @param peers members that authenticated over any link
     */
    fun tick(now: Long, groupFormed: Boolean, peers: Int): Action {
        if (phase == Phase.IDLE) return Action.NONE
        if (peers > 0) {
            phase = Phase.LINKED
            return Action.NONE
        }
        if (phase == Phase.LINKED) {
            // Keep the group while it exists: lost members look for it under the same name.
            return if (groupFormed) Action.NONE else start(now)
        }
        if (now < deadline) return Action.NONE
        val previous = phase
        phase = if (random.nextBoolean()) Phase.HOSTING else Phase.JOINING
        deadline = now + slot()
        return when {
            phase == previous && phase == Phase.HOSTING && groupFormed -> Action.NONE
            phase == Phase.HOSTING -> Action.HOST
            else -> Action.JOIN
        }
    }

    private fun slot() = SLOT + random.nextInt(SLOT_SPREAD)

    companion object {
        const val SLOT = 14_000L
        const val SLOT_SPREAD = 8_000
    }
}
