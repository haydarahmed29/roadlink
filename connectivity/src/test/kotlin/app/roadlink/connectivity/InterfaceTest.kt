package app.roadlink.connectivity

import app.roadlink.core.mesh.LinkKind
import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InterfaceTest {
    private fun classify(name: String, ip: String, wifi: Boolean = false) = classifyInterface(name, InetAddress.getByName(ip), wifi)

    @Test fun `wi-fi direct is recognised by name and by its fixed subnet`() {
        assertEquals(LinkKind.WIFI_DIRECT, classify("p2p-wlan0-0", "192.168.49.1"))
        assertEquals(LinkKind.WIFI_DIRECT, classify("wlan1", "192.168.49.203"))
    }

    @Test fun `a joined access point is LAN and an own access point is hotspot`() {
        assertEquals(LinkKind.LAN, classify("wlan0", "192.168.1.20", wifi = true))
        for (name in listOf("ap0", "swlan0", "softap0", "wlan1")) assertEquals(name, LinkKind.HOTSPOT, classify(name, "192.168.43.1"))
    }

    @Test fun `voice never leaves through mobile data or a VPN`() {
        for (name in listOf("rmnet_data0", "ccmni1", "tun0", "clat4", "lo")) assertNull(name, classify(name, "10.20.30.40"))
        assertNull("public address", classify("wlan0", "8.8.8.8", wifi = true))
    }

    @Test fun `subnet membership`() {
        val link = LocalLink("wlan0", LinkKind.LAN, InetAddress.getByName("192.168.1.20") as Inet4Address, 24, null)
        assertTrue(link.contains(InetAddress.getByName("192.168.1.200")))
        assertFalse(link.contains(InetAddress.getByName("192.168.2.20")))
        assertFalse(link.contains(InetAddress.getByName("fe80::1")))
    }
}
