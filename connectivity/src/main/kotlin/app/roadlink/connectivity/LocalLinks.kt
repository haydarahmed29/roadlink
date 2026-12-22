package app.roadlink.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.UdpTransport
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

/** One usable local IPv4 interface. */
data class LocalLink(val id: String, val kind: LinkKind, val address: Inet4Address, val prefix: Int, val broadcast: InetAddress?) {
    fun contains(other: InetAddress): Boolean {
        if (other !is Inet4Address) return false
        val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
        return address.toInt() and mask == other.toInt() and mask
    }
}

private fun Inet4Address.toInt(): Int = address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }

/** Names vary by vendor; the Wi-Fi Direct subnet is fixed by Android, so it wins over the name. */
fun classifyInterface(name: String, address: InetAddress, isWifiNetwork: Boolean): LinkKind? {
    val n = name.lowercase()
    val ip = address.hostAddress.orEmpty()
    return when {
        IGNORED.any(n::startsWith) -> null
        !address.isSiteLocalAddress && !address.isLinkLocalAddress -> null
        n.startsWith("p2p") || ip.startsWith("192.168.49.") -> LinkKind.WIFI_DIRECT
        isWifiNetwork -> LinkKind.LAN
        HOTSPOTS.any(n::startsWith) -> LinkKind.HOTSPOT
        n.startsWith("wlan") -> LinkKind.HOTSPOT
        n.startsWith("eth") || n.startsWith("usb") || n.startsWith("rndis") || n.startsWith("ncm") -> LinkKind.LAN
        else -> null
    }
}

private val IGNORED = listOf("lo", "rmnet", "ccmni", "tun", "ppp", "clat", "v4-", "dummy", "ipsec", "wwan", "pdp", "seth", "r_rmnet", "bt-pan")
private val HOTSPOTS = listOf("ap", "swlan", "softap", "wlan1", "wifi_br", "wigig")

/** Keeps one UDP socket open per usable interface and reports changes. */
class LocalLinks(
    context: Context,
    private val transport: UdpTransport,
    private val allowed: (LinkKind) -> Boolean,
    private val onOpened: (LocalLink) -> Unit,
    private val onClosed: (LocalLink) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifiNetworks = ConcurrentHashMap<Network, LinkProperties>()
    private val current = ConcurrentHashMap<String, LocalLink>()
    val links: Collection<LocalLink> get() = current.values

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            wifiNetworks[network] = properties
        }
        override fun onLost(network: Network) { wifiNetworks.remove(network) }
    }

    fun start() {
        // Without removing INTERNET the request would skip access points that have no uplink.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivity.registerNetworkCallback(request, callback)
    }

    fun stop() {
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        current.clear()
    }

    /** Called every couple of seconds; hotspot and Wi-Fi Direct interfaces raise no public callback. */
    @Synchronized
    fun refresh() {
        val found = scan()
        for (old in current.values.toList()) {
            if (found.none { it == old }) {
                current.remove(old.id)
                transport.closeLink(old.id)
                onClosed(old)
            }
        }
        for (link in found) {
            if (current.containsKey(link.id)) continue
            val network = networkFor(link.address)
            try {
                // Wi-Fi without internet is not the default network, so the socket must be bound to it.
                transport.openLink(link.id, link.kind, link.address) { socket -> network?.bindSocket(socket) }
            } catch (_: IOException) {
                continue
            }
            current[link.id] = link
            onOpened(link)
        }
    }

    private fun networkFor(address: InetAddress): Network? =
        wifiNetworks.entries.firstOrNull { (_, p) -> p.linkAddresses.any { it.address == address } }?.key

    private fun scan(): List<LocalLink> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.flatMap { nic ->
            nic.interfaceAddresses.mapNotNull { ia ->
                val address = ia.address as? Inet4Address ?: return@mapNotNull null
                val kind = classifyInterface(nic.name, address, networkFor(address) != null) ?: return@mapNotNull null
                if (!allowed(kind)) null
                else LocalLink("${nic.name}/${address.hostAddress}", kind, address, ia.networkPrefixLength.toInt(), ia.broadcast)
            }
        }
    } catch (_: SocketException) {
        emptyList()
    }
}
