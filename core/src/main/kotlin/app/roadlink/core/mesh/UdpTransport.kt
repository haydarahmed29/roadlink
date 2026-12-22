package app.roadlink.core.mesh

import app.roadlink.core.wire.Wire
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * One UDP socket per local interface. Binding to the interface address keeps traffic for
 * Wi-Fi Direct, hotspot and Wi-Fi apart even when the phone also has a mobile data route.
 */
class UdpTransport(private val onPacket: (ByteArray, Endpoint) -> Unit) : Transport {
    class Link(val id: String, val kind: LinkKind, val address: InetAddress, internal val socket: DatagramSocket) {
        val port: Int get() = socket.localPort
    }

    private val open = ConcurrentHashMap<String, Link>()
    val links: Collection<Link> get() = open.values

    /** [prepare] runs before the socket is used; Android binds it to a Network there. */
    fun openLink(
        id: String, kind: LinkKind, address: InetAddress, preferredPort: Int = PORT, prepare: (DatagramSocket) -> Unit = {},
    ): Link {
        closeLink(id)
        val socket = try {
            DatagramSocket(InetSocketAddress(address, preferredPort))
        } catch (_: BindException) {
            DatagramSocket(InetSocketAddress(address, 0))
        }
        // Expedited forwarding maps to the Wi-Fi voice access category (WMM AC_VO).
        runCatching { socket.trafficClass = 0xB8 }
        try {
            prepare(socket)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        val link = Link(id, kind, address, socket)
        open[id] = link
        Thread({ receive(link) }, "roadlink-udp-$id").apply { isDaemon = true; start() }
        return link
    }

    fun closeLink(id: String) { open.remove(id)?.socket?.close() }

    override fun canSend(endpoint: Endpoint) = endpoint is Endpoint.Udp

    override fun send(endpoint: Endpoint, data: ByteArray) {
        endpoint as Endpoint.Udp
        val link = open[endpoint.linkId] ?: return
        try {
            link.socket.send(DatagramPacket(data, data.size, endpoint.address))
        } catch (_: IOException) {
            // Unreachable right now. The mesh notices through missing pings.
        }
    }

    override fun close() = open.keys.toList().forEach(::closeLink)

    private fun receive(link: Link) {
        val buffer = ByteArray(Wire.MAX_PACKET + 1)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!link.socket.isClosed) {
            try {
                packet.length = buffer.size
                link.socket.receive(packet)
                if (packet.length !in Wire.HEADER..Wire.MAX_PACKET) continue
                val from = Endpoint.Udp(link.id, link.kind, packet.socketAddress as InetSocketAddress)
                onPacket(buffer.copyOf(packet.length), from)
            } catch (_: IOException) {
                if (link.socket.isClosed) return
                Thread.sleep(50)
            }
        }
    }

    companion object {
        const val PORT = 47630
        const val BEACON_PORT = 47631
    }
}
