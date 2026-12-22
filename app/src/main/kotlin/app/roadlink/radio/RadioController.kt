package app.roadlink.radio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.roadlink.audio.AudioDevice
import app.roadlink.audio.AudioRouter
import app.roadlink.audio.Cue
import app.roadlink.audio.VoiceEngine
import app.roadlink.connectivity.BeaconDiscovery
import app.roadlink.connectivity.BluetoothTransport
import app.roadlink.connectivity.HeardBeacon
import app.roadlink.connectivity.LocalLinks
import app.roadlink.connectivity.NearbyDevice
import app.roadlink.connectivity.NsdDiscovery
import app.roadlink.connectivity.WifiDirect
import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.crypto.toHex
import app.roadlink.core.mesh.Endpoint
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.MeshConfig
import app.roadlink.core.mesh.MeshEvent
import app.roadlink.core.mesh.MeshNode
import app.roadlink.core.mesh.MeshSnapshot
import app.roadlink.core.mesh.PeerState
import app.roadlink.core.mesh.UdpTransport
import app.roadlink.core.session.LinkMode
import app.roadlink.core.session.Problem
import app.roadlink.core.session.SessionInput
import app.roadlink.core.session.SessionState
import app.roadlink.core.session.WifiDirectPlanner
import app.roadlink.core.session.reduce
import app.roadlink.core.wire.PeerId
import app.roadlink.core.wire.RejectReason
import app.roadlink.data.AppSettings
import app.roadlink.data.Channel
import app.roadlink.data.DirectRole
import app.roadlink.data.TalkMode
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class RadioState(
    val session: SessionState = SessionState.Offline,
    val channel: Channel? = null,
    val mesh: MeshSnapshot = MeshSnapshot(),
    val transmitting: Boolean = false,
    val transmittingSince: Long = 0,
    /** Hands-free listening is on and the microphone is open. */
    val listening: Boolean = false,
    val problem: Problem? = null,
    val nearby: List<NearbyDevice> = emptyList(),
    val pairedPhones: List<NearbyDevice> = emptyList(),
    val directHost: Boolean? = null,
    val localAddress: String? = null,
    val sessionId: String? = null,
    /** Part of the state so that the notification follows a language change at once. */
    val language: String = "",
) {
    val isOn get() = session != SessionState.Offline
    val talkerName: String? get() = mesh.talker?.let { t -> mesh.peers.firstOrNull { it.id == t }?.name }
}

sealed interface RadioMessage {
    data class Joined(val name: String) : RadioMessage
    data class Left(val name: String) : RadioMessage
    data class Lost(val name: String) : RadioMessage
    data class PathChanged(val name: String, val kind: LinkKind) : RadioMessage
    data class Preempted(val by: String) : RadioMessage
    data class AudioLost(val old: AudioDevice, val new: AudioDevice?) : RadioMessage
    data object Busy : RadioMessage
    data object TimeLimit : RadioMessage
    data object InCall : RadioMessage
}

enum class Haptic { START, STOP, REFUSED }

/**
 * The radio itself: joins audio, mesh and connectivity, and exposes one [state] to the UI, the
 * notification and the headset button. Lives as long as the process; [RadioService] keeps the
 * process alive while the radio is on.
 */
class RadioController(private val context: Context, initial: AppSettings = AppSettings()) {
    /** Serialises every command, so a quick press and release can never overtake each other. */
    private val control = Executors.newSingleThreadExecutor { Thread(it, "roadlink-control") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + control)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(RadioState())
    val state: StateFlow<RadioState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<RadioMessage>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<RadioMessage> = _messages.asSharedFlow()
    private val _haptics = MutableSharedFlow<Haptic>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val haptics: SharedFlow<Haptic> = _haptics.asSharedFlow()

    val router: AudioRouter = AudioRouter(context) { lost ->
        _messages.tryEmit(RadioMessage.AudioLost(lost, activeOutput()))
    }
    private fun activeOutput(): AudioDevice? = router.routes.value.activeOutput

    val voice = VoiceEngine(context, EngineListener()).apply {
        setInputProvider { router.inputDevice() }
    }

    @Volatile private var settings = initial
    @Volatile private var session: Session? = null
    private var talkLimit: Job? = null
    private var focusRelease: Job? = null

    init {
        voice.settings = initial.voice
        scope.launch {
            router.routes.map { it.activeInput?.key }.distinctUntilChanged().collect { voice.restartCapture() }
        }
    }

    fun applySettings(new: AppSettings): Job = scope.launch {
        val old = settings
        settings = new
        voice.settings = new.voice
        if (old.inputKey != new.inputKey || old.outputKey != new.outputKey) router.prefer(new.inputKey, new.outputKey)
        if (old.displayName != new.displayName) session?.node?.rename(new.displayName)
        if (old.voice.noiseSuppression != new.voice.noiseSuppression || old.voice.echoCancellation != new.voice.echoCancellation ||
            old.voice.automaticGain != new.voice.automaticGain
        ) voice.restartCapture()
        if (old.talkMode != new.talkMode) {
            if (_state.value.transmitting) finishTalk()
            updateHandsFree()
        }
        if (old.linkMode != new.linkMode || old.directRole != new.directRole || old.localDiscovery != new.localDiscovery) {
            session?.reconfigure()
        }
    }

    // region Radio on and off

    /** Turns the radio on, or moves it to another channel. The foreground service calls [begin]. */
    fun start(channel: Channel) {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            _state.update { it.copy(problem = Problem.MIC_PERMISSION) }
            return
        }
        scope.launch {
            if (_state.value.isOn) {
                if (_state.value.channel == channel) return@launch
                end()
                _state.update { it.copy(channel = channel, session = it.session.reduce(SessionInput.Start)) }
                open(channel)
                return@launch
            }
            _state.update { it.copy(channel = channel, problem = null, session = it.session.reduce(SessionInput.Start)) }
            if (!RadioService.start(context)) {
                _state.update { it.copy(session = SessionState.Offline, problem = Problem.AUDIO_UNAVAILABLE) }
            }
        }
    }

    internal fun begin(): Job = scope.launch {
        val channel = _state.value.channel ?: return@launch
        if (_state.value.session == SessionState.Starting && session == null) open(channel)
    }

    fun stop(): Job = scope.launch { end() }

    /** The service is gone. A start requested in the meantime has no session yet and must survive. */
    internal fun serviceDestroyed(): Job = scope.launch { if (session != null) end() }

    private fun open(channel: Channel) {
        val keys = KeyCache.get(channel)
        router.prefer(settings.inputKey, settings.outputKey)
        router.activate()
        session = Session(channel, keys).also { it.start() }
        _state.update { it.copy(session = it.session.reduce(SessionInput.Ready), sessionId = session?.node?.self.toString()) }
    }

    private fun end() {
        talkLimit?.cancel()
        voice.setHandsFree(false)
        voice.stopTransmit()
        session?.stop()
        session = null
        voice.release()
        router.deactivate()
        _state.update { RadioState(problem = it.problem.takeIf { p -> p == Problem.MIC_PERMISSION }, language = it.language) }
    }

    fun setLanguage(tag: String) = _state.update { it.copy(language = tag) }

    fun clearProblem() = _state.update { it.copy(problem = null) }

    // endregion
    // region Talking

    fun pressTalk(): Job = scope.launch { beginTalk() }
    fun releaseTalk(): Job = scope.launch { if (_state.value.transmitting) finishTalk() }
    fun toggleTalk(): Job = scope.launch { if (_state.value.transmitting) finishTalk() else beginTalk() }

    private fun beginTalk(): Boolean {
        val node = session?.node ?: return false
        if (_state.value.transmitting) return true
        if (_state.value.session !is SessionState.Connected) return refuse(null)
        focusRelease?.cancel()
        if (!voice.acquireFocus()) return refuse(RadioMessage.InCall)
        if (!node.requestFloor()) return refuse(RadioMessage.Busy)
        voice.cue(Cue.GO)
        voice.startTransmit()
        markTransmitting()
        return true
    }

    private fun refuse(message: RadioMessage?): Boolean {
        message?.let(_messages::tryEmit)
        voice.cue(Cue.BUSY)
        _haptics.tryEmit(Haptic.REFUSED)
        return false
    }

    private fun markTransmitting() {
        _state.update { it.copy(transmitting = true, transmittingSince = MeshNode.now()) }
        _haptics.tryEmit(Haptic.START)
        talkLimit?.cancel()
        // A stuck button or forgotten toggle must not hold the channel and the microphone open.
        talkLimit = scope.launch {
            delay(settings.talkLimitSeconds * 1_000L)
            if (_state.value.transmitting) {
                _messages.tryEmit(RadioMessage.TimeLimit)
                finishTalk()
                if (settings.talkMode == TalkMode.VOICE) voice.restartCapture()
            }
        }
    }

    private fun finishTalk() {
        voice.stopTransmit()
        talkLimit?.cancel()
        val since = _state.value.transmittingSince
        _state.update { it.copy(transmitting = false) }
        _haptics.tryEmit(Haptic.STOP)
        // Normally the last frame releases the floor. This covers a microphone that died.
        scope.launch {
            delay(400)
            if (!_state.value.transmitting && _state.value.transmittingSince == since) session?.node?.releaseFloor()
        }
        releaseFocusLater()
    }

    private fun releaseFocusLater() {
        focusRelease?.cancel()
        focusRelease = scope.launch {
            delay(800)
            if (!_state.value.transmitting && _state.value.mesh.talker == null) voice.releaseFocus()
        }
    }

    private fun updateHandsFree() {
        val on = settings.talkMode == TalkMode.VOICE && _state.value.session is SessionState.Connected && !interrupted
        voice.setHandsFree(on)
        _state.update { it.copy(listening = on) }
    }

    @Volatile private var interrupted = false

    private inner class EngineListener : VoiceEngine.Listener {
        override fun onSpeechDetected(): Boolean {
            val node = session?.node ?: return false
            if (!voice.acquireFocus() || !node.requestFloor()) return false
            markTransmitting()
            return true
        }

        override fun onEncodedFrame(payload: ByteArray, last: Boolean) {
            session?.node?.sendVoice(payload, last)
            if (last) scope.launch {
                if (settings.talkMode == TalkMode.VOICE && _state.value.transmitting) finishTalk()
            }
        }

        override fun onCaptureFailed() {
            scope.launch {
                if (_state.value.transmitting) finishTalk()
                session?.node?.releaseFloor()
                _state.update { it.copy(problem = Problem.AUDIO_UNAVAILABLE, listening = false) }
            }
        }

        override fun onInterrupted() {
            interrupted = true
            scope.launch {
                if (_state.value.transmitting) finishTalk()
                updateHandsFree()
            }
        }

        override fun onInterruptionEnded() {
            interrupted = false
            scope.launch { updateHandsFree() }
        }
    }

    // endregion
    // region Devices

    fun scan(): Job = scope.launch { session?.scan() }
    fun connect(device: NearbyDevice): Job = scope.launch { session?.connect(device) }
    fun disconnectDirect(): Job = scope.launch { session?.disconnectDirect() }
    fun reconnect(): Job = scope.launch { session?.reconnect() }

    // endregion

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private val canUseBluetooth
        get() = Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)

    /** Everything that exists only while the radio is on. */
    private inner class Session(val channel: Channel, private val keys: ChannelKeys) {
        private val tagHex = keys.tag.toHex()
        val node = MeshNode(PeerId(SecureRandom().nextLong()), settings.displayName, keys, MeshConfig(maxParticipants = MAX_MEMBERS), ::onMesh)
        private val udp = UdpTransport(node::receive)
        private val links: LocalLinks = LocalLinks(context, udp, ::allows, onOpened = {
            restartNsd()
            _state.update { s -> s.copy(localAddress = localAddress()) }
        }, onClosed = {
            node.removeLink(it.id)
            if (_state.value.session is SessionState.Connected) report(Problem.NETWORK_CHANGED)
            _state.update { s -> s.copy(localAddress = localAddress()) }
        })
        private val beacon = BeaconDiscovery(context, { links.links }, ::onHeard)
        private val nsd = NsdDiscovery(context, { links.links }, ::onHeard) { report(Problem.DISCOVERY_FAILED) }
        private val direct = WifiDirect(context) { lastDirectFailure = it }
        @Volatile private var lastDirectFailure: Int? = null
        private var bluetooth: BluetoothTransport? = null
        private val planner = WifiDirectPlanner()
        private val nearby = ConcurrentHashMap<String, NearbyDevice>()
        private val job = SupervisorJob()
        private val jobs = CoroutineScope(job + Dispatchers.IO)
        private var startedAt = MeshNode.now()
        private var lastBluetoothRound = 0L

        private fun usesDirect() = settings.linkMode == LinkMode.AUTO || settings.linkMode == LinkMode.WIFI_DIRECT
        private fun usesLocal() = settings.linkMode == LinkMode.AUTO || settings.linkMode == LinkMode.LOCAL_NETWORK

        private fun allows(kind: LinkKind) = when (kind) {
            LinkKind.WIFI_DIRECT -> usesDirect()
            LinkKind.LAN, LinkKind.HOTSPOT -> usesLocal()
            LinkKind.BLUETOOTH -> false
        }

        private val canUseDirect get() = direct.isSupported && granted(WifiDirect.requiredPermission)

        fun start() {
            node.attach(udp)
            links.start()
            beacon.start()
            configure()
            jobs.launch { node.snapshot.collect { snapshot -> scope.launch { onSnapshot(snapshot) } } }
            jobs.launch { direct.state.collect { s -> _state.update { it.copy(directHost = if (s.groupFormed) s.isHost else null) } } }
            jobs.launch {
                direct.peers.collect { peers ->
                    peers.forEach { p ->
                        val same = p.channelTag == tagHex
                        nearby["p2p:${p.mac}"] = NearbyDevice("p2p:${p.mac}", p.name, LinkKind.WIFI_DIRECT, same, MeshNode.now(), p.mac)
                    }
                    publishNearby()
                }
            }
            jobs.launch {
                var second = 0
                while (isActive) {
                    val quiet = _state.value.session !is SessionState.Connected
                    if (second % 2 == 0) links.refresh()
                    // Beacons are frequent only while they are needed, to spare the battery.
                    if (second % (if (quiet) 2 else 10) == 0) beacon.announce(node, udp)
                    tickDirect()
                    tickBluetooth(quiet)
                    checkEnvironment(second)
                    publishNearby()
                    second++
                    delay(1_000)
                }
            }
        }

        fun reconfigure() {
            planner.stop()
            configure()
            links.refresh()
        }

        private fun configure() {
            startedAt = MeshNode.now()
            if (usesDirect()) {
                if (!direct.isSupported) {
                    if (settings.linkMode == LinkMode.WIFI_DIRECT) report(Problem.WIFI_DIRECT_UNSUPPORTED)
                } else if (!canUseDirect) report(Problem.NEARBY_PERMISSION)
                else {
                    direct.start()
                    if (settings.directRole == DirectRole.AUTO) act(planner.start(MeshNode.now()))
                    else lastDirectAttempt = 0
                }
            } else direct.stop()

            val wantsBluetooth = settings.linkMode == LinkMode.BLUETOOTH || settings.linkMode == LinkMode.AUTO
            if (wantsBluetooth && bluetooth == null) {
                if (canUseBluetooth) {
                    bluetooth = BluetoothTransport(context, node::receive) { node.addCandidate(it, null) }
                        .also { node.attach(it); it.listen() }
                } else if (settings.linkMode == LinkMode.BLUETOOTH) report(Problem.BLUETOOTH_PERMISSION)
            } else if (!wantsBluetooth) {
                bluetooth?.let { node.detach(it); it.close(); node.removeLink("bluetooth") }
                bluetooth = null
            }
            restartNsd()
        }

        private fun restartNsd() {
            val port = udp.links.firstOrNull()?.port
            if (settings.localDiscovery && port != null) nsd.start(node, port) else nsd.stop()
        }

        fun stop() {
            job.cancelChildren()
            job.cancel()
            nsd.stop()
            beacon.stop()
            links.stop()
            direct.stop()
            node.shutdown()
        }

        // Wi-Fi Direct

        private var lastDirectAttempt = 0L

        private fun act(action: WifiDirectPlanner.Action) {
            when (action) {
                WifiDirectPlanner.Action.JOIN -> direct.join(keys.wifiDirectName, keys.wifiDirectPassphrase)
                WifiDirectPlanner.Action.HOST -> direct.host(keys.wifiDirectName, keys.wifiDirectPassphrase)
                WifiDirectPlanner.Action.NONE -> Unit
            }
        }

        private fun tickDirect() {
            val now = MeshNode.now()
            val formed = direct.state.value.groupFormed
            // An invitation nobody accepted must not switch automatic linking off for good.
            if (userDirect && !formed && now - userDirectSince > 60_000) {
                userDirect = false
                report(Problem.CONNECTION_TIMEOUT)
            }
            if (!usesDirect() || !canUseDirect || userDirect) return seedHost()
            val peers = node.snapshot.value.connected.size
            when (settings.directRole) {
                DirectRole.AUTO -> act(planner.tick(now, formed, peers))
                DirectRole.HOST -> if (!formed && now - lastDirectAttempt > 15_000) {
                    lastDirectAttempt = now
                    act(WifiDirectPlanner.Action.HOST)
                }
                DirectRole.JOIN -> if (!formed && now - lastDirectAttempt > 15_000) {
                    lastDirectAttempt = now
                    act(WifiDirectPlanner.Action.JOIN)
                }
            }
            seedHost()
        }

        /** The group host has a known address, so members can greet it before discovery finds anything. */
        private fun seedHost() {
            val s = direct.state.value
            val host = s.hostAddress ?: return
            if (s.isHost) return
            val link = links.links.firstOrNull { it.kind == LinkKind.WIFI_DIRECT } ?: return
            node.addCandidate(Endpoint.Udp(link.id, link.kind, InetSocketAddress(host, UdpTransport.PORT)), null, pinned = true)
        }

        /** Set when the user picked a phone by hand, so the planner does not tear that link down. */
        private var userDirect = false
        private var userDirectSince = 0L

        fun disconnectDirect() {
            userDirect = false
            planner.stop()
            direct.stop()
            direct.start()
        }

        // Bluetooth

        private fun tickBluetooth(quiet: Boolean) {
            val bt = bluetooth ?: return
            val now = MeshNode.now()
            if (now - lastPairedRefresh > 10_000) {
                lastPairedRefresh = now
                val phones = bt.pairedPhones().map { NearbyDevice("bt:${it.mac}", it.name, LinkKind.BLUETOOTH, false, now, it.mac) }
                _state.update { it.copy(pairedPhones = phones) }
            }
            if (!quiet || !bt.isEnabled) return
            // In automatic mode Bluetooth is the last resort.
            val patience = if (settings.linkMode == LinkMode.BLUETOOTH) 0 else 45_000
            if (now - startedAt < patience || now - lastBluetoothRound < 30_000) return
            lastBluetoothRound = now
            bt.pairedPhones().take(7).forEach { bt.connect(it.mac) {} }
        }

        private var lastPairedRefresh = 0L

        // Discovery

        fun scan() {
            nearby.values.removeAll { MeshNode.now() - it.lastSeen > 5_000 }
            restartNsd()
            jobs.launch { repeat(3) { beacon.announce(node, udp); delay(400) } }
            if (usesDirect() && canUseDirect && !direct.state.value.groupFormed) direct.discover(settings.displayName, tagHex)
        }

        fun connect(device: NearbyDevice) {
            when (device.kind) {
                LinkKind.WIFI_DIRECT -> device.hardwareAddress?.let {
                    userDirect = true
                    userDirectSince = MeshNode.now()
                    planner.stop()
                    direct.connect(it)
                }
                LinkKind.BLUETOOTH -> device.hardwareAddress?.let { mac ->
                    if (bluetooth?.isEnabled != true) report(Problem.BLUETOOTH_OFF)
                    else bluetooth?.connect(mac) { report(Problem.CONNECTION_TIMEOUT) }
                }
                else -> node.reconnectNow()
            }
        }

        fun reconnect() {
            node.reconnectNow()
            lastDirectAttempt = 0
            if (usesDirect() && canUseDirect && settings.directRole == DirectRole.AUTO && !direct.state.value.groupFormed) {
                userDirect = false
                act(planner.start(MeshNode.now()))
            }
        }

        private fun onHeard(heard: HeardBeacon) {
            val b = heard.beacon
            if (b.sender == node.self) return
            val same = b.tag.contentEquals(keys.tag)
            nearby[b.sender.toString()] = NearbyDevice(b.sender.toString(), b.name, heard.link.kind, same, MeshNode.now())
            if (!same) return
            if (b.authentic(keys.discoveryKey)) {
                node.addCandidate(Endpoint.Udp(heard.link.id, heard.link.kind, InetSocketAddress(heard.address, b.port)), b.sender)
            } else report(Problem.WRONG_PASSWORD)
        }

        private fun publishNearby() {
            val now = MeshNode.now()
            nearby.values.removeAll { now - it.lastSeen > 40_000 }
            val connected = node.snapshot.value.connected.map { it.id.toString() }.toSet()
            val list = nearby.values.filter { it.id !in connected }.sortedBy { it.name.lowercase() }
            if (list != _state.value.nearby) _state.update { it.copy(nearby = list) }
        }

        private fun localAddress(): String? = links.links.joinToString { it.address.hostAddress.orEmpty() }.ifEmpty { null }

        private fun checkEnvironment(second: Int) {
            if (second != 6 || _state.value.session is SessionState.Connected || _state.value.problem != null) return
            val wifi = context.getSystemService(WifiManager::class.java)
            when {
                settings.linkMode == LinkMode.BLUETOOTH -> if (bluetooth?.isEnabled != true) report(Problem.BLUETOOTH_OFF)
                !wifi.isWifiEnabled && links.links.isEmpty() -> report(Problem.WIFI_OFF)
                settings.linkMode == LinkMode.LOCAL_NETWORK && links.links.isEmpty() -> report(Problem.NO_LOCAL_NETWORK)
            }
        }

        private fun report(problem: Problem) {
            if (_state.value.problem == null || problem == Problem.WRONG_PASSWORD) _state.update { it.copy(problem = problem) }
        }

        // Mesh

        private fun onSnapshot(snapshot: MeshSnapshot) {
            if (session !== this) return
            val before = _state.value.session
            val lost = snapshot.peers.count { it.state == PeerState.LOST }
            _state.update {
                it.copy(
                    mesh = snapshot,
                    session = it.session.reduce(SessionInput.Peers(snapshot.connected.size, lost, snapshot.connected.firstOrNull()?.kind)),
                )
            }
            val after = _state.value.session
            if (before is SessionState.Connected != after is SessionState.Connected) {
                if (after is SessionState.Connected) _state.update { it.copy(problem = null) }
                else if (_state.value.transmitting) finishTalk()
                updateHandsFree()
            }
            if (after == SessionState.Reconnecting && !settings.autoReconnect) end()
        }

        /** Mesh thread. */
        private fun onMesh(event: MeshEvent) {
            when (event) {
                is MeshEvent.Voice -> voice.play(event.turn, event.seq, event.last, event.payload)
                is MeshEvent.TalkStarted -> {
                    voice.remoteTalking = true
                    scope.launch { focusRelease?.cancel(); voice.acquireFocus() }
                }
                MeshEvent.TalkStopped -> {
                    voice.remoteTalking = false
                    scope.launch { releaseFocusLater() }
                }
                is MeshEvent.Preempted -> {
                    voice.stopTransmit()
                    scope.launch {
                        if (_state.value.transmitting) finishTalk()
                        _messages.tryEmit(RadioMessage.Preempted(nameOf(event.by)))
                        voice.cue(Cue.BUSY)
                        _haptics.tryEmit(Haptic.REFUSED)
                    }
                }
                is MeshEvent.LossReport -> voice.bitrate.onReport(event.worstLossPercent)
                is MeshEvent.PeerJoined -> _messages.tryEmit(RadioMessage.Joined(event.name))
                is MeshEvent.PeerLeft -> _messages.tryEmit(RadioMessage.Left(event.name))
                is MeshEvent.PeerLost -> _messages.tryEmit(RadioMessage.Lost(event.name))
                is MeshEvent.PathChanged -> _messages.tryEmit(RadioMessage.PathChanged(event.name, event.kind))
                is MeshEvent.Rejected -> report(
                    if (event.reason == RejectReason.ROOM_FULL) Problem.ROOM_FULL else Problem.WRONG_PASSWORD,
                )
                is MeshEvent.HandshakeTimeout ->
                    if (_state.value.session !is SessionState.Connected) report(Problem.CONNECTION_TIMEOUT)
            }
        }

        private fun nameOf(id: PeerId) = node.snapshot.value.peers.firstOrNull { it.id == id }?.name.orEmpty()
    }

    /** Key stretching is slow on purpose, so the result is kept for the running process. */
    private object KeyCache {
        private var last: Pair<Channel, ChannelKeys>? = null

        @Synchronized
        fun get(channel: Channel): ChannelKeys {
            last?.let { (c, k) -> if (c.code == channel.code && c.password == channel.password) return k }
            return ChannelKeys.derive(channel.code, channel.password).also { last = channel to it }
        }
    }

    companion object { const val MAX_MEMBERS = 8 }
}
