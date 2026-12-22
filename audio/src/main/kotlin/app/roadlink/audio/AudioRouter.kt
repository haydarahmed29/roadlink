package app.roadlink.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioDeviceKind { SPEAKER, EARPIECE, BUILT_IN_MIC, WIRED, USB, BLUETOOTH, OTHER }

/** [key] survives reconnection of the same accessory, unlike the platform's device id. */
data class AudioDevice(val key: String, val kind: AudioDeviceKind, val name: String)

data class AudioRoutes(
    val inputs: List<AudioDevice> = emptyList(),
    val outputs: List<AudioDevice> = emptyList(),
    val activeInput: AudioDevice? = null,
    val activeOutput: AudioDevice? = null,
)

/**
 * Chooses where voice comes from and goes to. In automatic mode a headset wins over the phone:
 * Bluetooth, then USB, then wired, then the loudspeaker. The earpiece is never picked by itself.
 */
class AudioRouter(context: Context, private val onDeviceLost: (AudioDevice) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val _routes = MutableStateFlow(AudioRoutes())
    val routes: StateFlow<AudioRoutes> = _routes.asStateFlow()

    private var preferredInput: String? = null
    private var preferredOutput: String? = null
    private var active = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            val lost = _routes.value.activeOutput
            refresh()
            if (active && lost != null && _routes.value.outputs.none { it.key == lost.key }) onDeviceLost(lost)
        }
    }

    init {
        manager.registerAudioDeviceCallback(callback, handler)
        refresh()
    }

    /** Null means automatic. */
    fun prefer(input: String?, output: String?) = handler.post {
        preferredInput = input
        preferredOutput = output
        refresh()
    }

    /** Takes over the voice route for as long as the radio is on. */
    fun activate() = handler.post {
        active = true
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        refresh()
    }

    fun deactivate() = handler.post {
        active = false
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice() else legacyBluetooth(false)
        manager.mode = AudioManager.MODE_NORMAL
        refresh()
    }

    fun inputDevice(): AudioDeviceInfo? = _routes.value.activeInput?.let { find(AudioManager.GET_DEVICES_INPUTS, it.key) }

    private fun find(flag: Int, key: String) = manager.getDevices(flag).firstOrNull { describe(it)?.key == key }

    private fun refresh() {
        val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull(::describe).distinctBy { it.key }
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull(::describe).distinctBy { it.key }
        val output = outputs.firstOrNull { it.key == preferredOutput } ?: AUTO_ORDER.firstNotNullOfOrNull { k -> outputs.firstOrNull { it.kind == k } }
        val input = inputs.firstOrNull { it.key == preferredInput }
            ?: inputs.firstOrNull { it.kind == output?.kind && it.kind in HEADSETS }
            ?: inputs.firstOrNull { it.kind == AudioDeviceKind.BUILT_IN_MIC }
            ?: inputs.firstOrNull()
        if (active && output != null) apply(output)
        _routes.value = AudioRoutes(inputs, outputs, input, output)
    }

    private fun apply(output: AudioDevice) {
        if (Build.VERSION.SDK_INT >= 31) {
            val device = manager.availableCommunicationDevices.firstOrNull { describe(it)?.key == output.key }
            if (device != null && manager.communicationDevice?.id != device.id) manager.setCommunicationDevice(device)
        } else {
            legacyBluetooth(output.kind == AudioDeviceKind.BLUETOOTH)
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = output.kind == AudioDeviceKind.SPEAKER
        }
    }

    private var scoRequested = false

    @Suppress("DEPRECATION")
    private fun legacyBluetooth(on: Boolean) {
        if (on == scoRequested) return
        scoRequested = on
        if (on) {
            manager.startBluetoothSco()
            manager.isBluetoothScoOn = true
        } else {
            manager.isBluetoothScoOn = false
            manager.stopBluetoothSco()
        }
    }

    private fun describe(d: AudioDeviceInfo): AudioDevice? {
        val kind = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDeviceKind.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDeviceKind.EARPIECE
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioDeviceKind.BUILT_IN_MIC
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioDeviceKind.WIRED
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> AudioDeviceKind.USB
            // Voice profiles only. A2DP has no microphone and adds a long delay.
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID ->
                AudioDeviceKind.BLUETOOTH
            else -> return null
        }
        val name = d.productName?.toString().orEmpty()
        val external = kind in HEADSETS
        return AudioDevice(if (external) "$kind:$name" else kind.name, kind, if (external) name else "")
    }

    fun release() {
        deactivate()
        handler.post { manager.unregisterAudioDeviceCallback(callback) }
    }

    private companion object {
        val HEADSETS = setOf(AudioDeviceKind.BLUETOOTH, AudioDeviceKind.USB, AudioDeviceKind.WIRED)
        val AUTO_ORDER = listOf(AudioDeviceKind.BLUETOOTH, AudioDeviceKind.USB, AudioDeviceKind.WIRED, AudioDeviceKind.SPEAKER, AudioDeviceKind.EARPIECE)
    }
}
