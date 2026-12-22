package app.roadlink.connectivity

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectState(
    val enabled: Boolean = true,
    val groupFormed: Boolean = false,
    val isHost: Boolean = false,
    val hostAddress: InetAddress? = null,
)

data class WifiDirectPeer(val mac: String, val name: String, val channelTag: String)

/**
 * Wi-Fi Direct group management. On Android 10 and later the group name and passphrase come from
 * the channel key, so members join without the system invitation dialog. Android 9 falls back to
 * push-button pairing, where the other phone has to accept.
 *
 * Callers must hold the permission from [requiredPermission].
 */
@SuppressLint("MissingPermission")
class WifiDirect(private val context: Context, private val onFailure: (Int) -> Unit) {
    private val manager: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var channel: WifiP2pManager.Channel? = null

    private val _state = MutableStateFlow(WifiDirectState())
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()
    private val _peers = MutableStateFlow<List<WifiDirectPeer>>(emptyList())
    val peers: StateFlow<List<WifiDirectPeer>> = _peers.asStateFlow()

    val isSupported: Boolean
        get() = manager != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val on = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    _state.value = if (on) _state.value.copy(enabled = true) else WifiDirectState(enabled = false)
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refreshConnection()
            }
        }
    }

    fun start() = handler.post {
        if (!isSupported || channel != null) return@post
        channel = manager?.initialize(context, Looper.getMainLooper()) {
            // The framework dropped us, for example after Wi-Fi restarted.
            _state.value = WifiDirectState()
            channel = null
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }, ContextCompat.RECEIVER_EXPORTED)
        refreshConnection()
    }

    fun stop() = handler.post {
        val ch = channel ?: return@post
        runCatching { context.unregisterReceiver(receiver) }
        manager?.clearLocalServices(ch, null)
        manager?.clearServiceRequests(ch, null)
        manager?.cancelConnect(ch, null)
        manager?.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = close(ch)
            override fun onFailure(reason: Int) = close(ch)
        })
        channel = null
        _state.value = WifiDirectState()
        _peers.value = emptyList()
    }

    private fun close(ch: WifiP2pManager.Channel) = ch.close()

    private fun refreshConnection() {
        val ch = channel ?: return
        manager?.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
            val formed = info?.groupFormed == true
            _state.value = _state.value.copy(
                groupFormed = formed,
                isHost = formed && info!!.isGroupOwner,
                hostAddress = if (formed) info!!.groupOwnerAddress else null,
            )
        }
    }

    /** Advertises this phone and looks for other ROADLINK phones without connecting. */
    fun discover(ownName: String, ownTag: String) = handler.post {
        val m = manager ?: return@post
        val ch = channel ?: return@post
        val found = LinkedHashMap<String, WifiDirectPeer>()
        m.setDnsSdResponseListeners(ch, null) { fullName, record, device ->
            if (SERVICE !in fullName.lowercase()) return@setDnsSdResponseListeners
            found[device.deviceAddress] = WifiDirectPeer(
                device.deviceAddress, record["n"]?.take(48)?.ifBlank { null } ?: device.deviceName, record["t"].orEmpty(),
            )
            _peers.value = found.values.toList()
        }
        val service = WifiP2pDnsSdServiceInfo.newInstance("roadlink", "$SERVICE._udp", mapOf("n" to ownName, "t" to ownTag))
        m.clearLocalServices(ch, then { m.addLocalService(ch, service, then {
            m.clearServiceRequests(ch, then {
                m.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(), then {
                    m.discoverServices(ch, report)
                })
            })
        }) })
    }

    fun host(networkName: String, passphrase: String) = handler.post {
        resetThen { m, ch ->
            if (Build.VERSION.SDK_INT >= 29) m.createGroup(ch, config(networkName, passphrase), report)
            else m.createGroup(ch, report)
        }
    }

    fun join(networkName: String, passphrase: String) = handler.post {
        if (Build.VERSION.SDK_INT < 29) return@post
        resetThen { m, ch -> m.connect(ch, config(networkName, passphrase), report) }
    }

    /** Push-button connect to one discovered phone. */
    fun connect(mac: String) = handler.post {
        resetThen { m, ch ->
            m.connect(ch, WifiP2pConfig().apply { deviceAddress = mac; wps.setup = WpsInfo.PBC }, report)
        }
    }

    private fun resetThen(block: (WifiP2pManager, WifiP2pManager.Channel) -> Unit) {
        val m = manager ?: return
        val ch = channel ?: return
        // Both calls fail harmlessly when there is nothing to undo.
        m.cancelConnect(ch, always { m.removeGroup(ch, always { block(m, ch) }) })
    }

    @RequiresApi(29)
    private fun config(name: String, passphrase: String): WifiP2pConfig =
        WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(passphrase).build()

    private val report = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = Unit
        override fun onFailure(reason: Int) = this@WifiDirect.onFailure(reason)
    }

    private fun then(block: () -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = block()
        override fun onFailure(reason: Int) = this@WifiDirect.onFailure(reason)
    }

    private fun always(block: () -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = block()
        override fun onFailure(reason: Int) = block()
    }

    companion object {
        private const val SERVICE = "_roadlink"

        val requiredPermission: String
            get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
            else Manifest.permission.ACCESS_FINE_LOCATION
    }
}
