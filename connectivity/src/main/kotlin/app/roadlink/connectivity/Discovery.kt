package app.roadlink.connectivity

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.MeshNode
import app.roadlink.core.mesh.UdpTransport
import app.roadlink.core.wire.Beacon
import app.roadlink.core.wire.Wire
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** A presence announcement heard on a local link. Its MAC has not been checked yet. */
class HeardBeacon(val beacon: Beacon, val address: InetAddress, val link: LocalLink)

private fun parseBeacon(raw: ByteArray): Beacon? {
    val header = Wire.readHeader(raw) ?: return null
    return if (header.type == Wire.BEACON) Beacon.parse(raw, header.sender) else null
}

/**
 * Broadcast presence. It complements NSD, which many hotspots and Wi-Fi Direct groups do not
 * forward between clients.
 */
class BeaconDiscovery(
    context: Context,
    private val links: () -> Collection<LocalLink>,
    private val onHeard: (HeardBeacon) -> Unit,
) {
    private val multicastLock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createMulticastLock("roadlink:discovery").apply { setReferenceCounted(false) }
    @Volatile private var receiver: DatagramSocket? = null

    fun start() {
        runCatching { multicastLock.acquire() }
        val socket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UdpTransport.BEACON_PORT))
            }
        } catch (_: IOException) {
            return
        }
        receiver = socket
        Thread({ receive(socket) }, "roadlink-beacon").apply { isDaemon = true; start() }
    }

    fun stop() {
        receiver?.close()
        receiver = null
        runCatching { multicastLock.release() }
    }

    fun announce(node: MeshNode, transport: UdpTransport) {
        for (link in links()) {
            val port = transport.links.firstOrNull { it.id == link.id }?.port ?: continue
            val data = node.beacon(port).encode()
            val target = link.broadcast ?: continue
            try {
                // Sent from an ephemeral socket on the link's address, so the right interface is used.
                DatagramSocket(InetSocketAddress(link.address, 0)).use {
                    it.broadcast = true
                    it.send(DatagramPacket(data, data.size, target, UdpTransport.BEACON_PORT))
                }
            } catch (_: IOException) {
                // The interface may be going down; the next round decides.
            }
        }
    }

    private fun receive(socket: DatagramSocket) {
        val buffer = ByteArray(256)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!socket.isClosed) {
            try {
                packet.length = buffer.size
                socket.receive(packet)
            } catch (_: IOException) {
                return
            }
            val link = links().firstOrNull { it.contains(packet.address) } ?: continue
            val beacon = parseBeacon(buffer.copyOf(packet.length)) ?: continue
            onHeard(HeardBeacon(beacon, packet.address, link))
        }
    }
}

/** DNS-SD through Android's NsdManager. The TXT record carries the same signed beacon as the broadcast. */
class NsdDiscovery(
    context: Context,
    private val links: () -> Collection<LocalLink>,
    private val onHeard: (HeardBeacon) -> Unit,
    private val onFailed: () -> Unit,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var ownName = ""

    fun start(node: MeshNode, port: Int) = handler.post {
        stopNow()
        ownName = "roadlink-${node.self}"
        val info = NsdServiceInfo().apply {
            serviceName = ownName
            serviceType = TYPE
            setPort(port)
            setAttribute(TXT_KEY, Base64.encodeToString(node.beacon(port).encode(), Base64.NO_WRAP or Base64.NO_PADDING))
        }
        val r = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = onFailed()
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onServiceRegistered(info: NsdServiceInfo) { ownName = info.serviceName }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        val d = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type: String, code: Int) = onFailed()
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                handler.post {
                    if (info.serviceName != ownName && pending.size < 32) pending.addLast(info)
                    resolveNext()
                }
            }
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, r)
            registration = r
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, d)
            discovery = d
        } catch (_: RuntimeException) {
            onFailed()
        }
    }

    fun stop() = handler.post(::stopNow)

    private fun stopNow() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        pending.clear()
        resolving = false
    }

    /** Older platforms fail when two resolves overlap, so they run one at a time. */
    private fun resolveNext() {
        if (resolving) return
        val info = pending.removeFirstOrNull() ?: return
        resolving = true
        fun done() = handler.post { resolving = false; resolveNext() }
        @Suppress("DEPRECATION")
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) { done() }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val raw = info.attributes[TXT_KEY]?.let { runCatching { Base64.decode(it, Base64.NO_PADDING) }.getOrNull() }
                    val address = info.host
                    val beacon = raw?.let(::parseBeacon)
                    val link = address?.let { a -> links().firstOrNull { it.contains(a) } }
                    if (beacon != null && link != null) onHeard(HeardBeacon(beacon, address, link))
                    done()
                }
            })
        } catch (_: RuntimeException) {
            done()
        }
    }

    private companion object {
        const val TYPE = "_roadlink._udp"
        const val TXT_KEY = "b"
    }
}

/** Entry in the list of devices around this phone. Nothing here is estimated or invented. */
data class NearbyDevice(
    val id: String,
    val name: String,
    val kind: LinkKind,
    /** Uses the same room code as this phone. */
    val sameChannel: Boolean,
    val lastSeen: Long,
    /** MAC address for Wi-Fi Direct peers and paired Bluetooth devices that need an explicit connect. */
    val hardwareAddress: String? = null,
)
