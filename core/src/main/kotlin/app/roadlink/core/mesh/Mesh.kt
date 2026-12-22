package app.roadlink.core.mesh

import app.roadlink.core.wire.PeerId
import app.roadlink.core.wire.RejectReason
import java.net.InetSocketAddress

enum class LinkKind { WIFI_DIRECT, LAN, HOTSPOT, BLUETOOTH }

/** Somewhere a datagram can be sent. [linkId] names the local interface or socket that reaches it. */
sealed interface Endpoint {
    val linkId: String
    val kind: LinkKind

    data class Udp(override val linkId: String, override val kind: LinkKind, val address: InetSocketAddress) : Endpoint
    data class Bluetooth(val mac: String) : Endpoint {
        override val linkId get() = "bluetooth"
        override val kind get() = LinkKind.BLUETOOTH
    }
}

sealed interface Path {
    data class Direct(val endpoint: Endpoint) : Path
    data class Via(val relay: PeerId) : Path
}

enum class PeerState { CONNECTED, WEAK, LOST }

data class PeerInfo(
    val id: PeerId,
    val name: String,
    val state: PeerState,
    val kind: LinkKind,
    val relayedBy: PeerId?,
    /** All metrics are null until they have been measured. */
    val rttMs: Int?,
    val jitterMs: Int?,
    val lossPercent: Int?,
)

data class MeshSnapshot(
    val peers: List<PeerInfo> = emptyList(),
    val talker: PeerId? = null,
    val bitrateLossPercent: Int? = null,
) {
    val connected: List<PeerInfo> get() = peers.filter { it.state != PeerState.LOST }
}

sealed interface MeshEvent {
    data class PeerJoined(val id: PeerId, val name: String) : MeshEvent
    data class PeerLeft(val id: PeerId, val name: String) : MeshEvent
    data class PeerLost(val id: PeerId, val name: String) : MeshEvent
    data class PathChanged(val id: PeerId, val name: String, val kind: LinkKind) : MeshEvent
    data class Rejected(val reason: RejectReason) : MeshEvent
    data class HandshakeTimeout(val endpoint: Endpoint) : MeshEvent
    data class TalkStarted(val peer: PeerId) : MeshEvent
    data object TalkStopped : MeshEvent
    data class Preempted(val by: PeerId) : MeshEvent
    class Voice(val peer: PeerId, val turn: Int, val seq: Long, val last: Boolean, val payload: ByteArray) : MeshEvent
    data class LossReport(val worstLossPercent: Int) : MeshEvent
}

data class MeshConfig(
    val maxParticipants: Int = 8,
    val pingIntervalMs: Long = 1_000,
    val weakAfterMs: Long = 3_500,
    val lostAfterMs: Long = 8_000,
    val forgetAfterMs: Long = 90_000,
    val rekeyAfterMs: Long = 30 * 60_000,
)
