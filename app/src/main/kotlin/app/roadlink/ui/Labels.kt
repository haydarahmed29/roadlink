package app.roadlink.ui

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.roadlink.R
import app.roadlink.audio.AudioDevice
import app.roadlink.audio.AudioDeviceKind
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.PeerInfo
import app.roadlink.core.mesh.PeerState
import app.roadlink.core.session.Problem
import app.roadlink.core.session.SessionState
import app.roadlink.radio.RadioMessage

/** Single place where domain values become words, so nothing is translated twice or forgotten. */

val LinkKind.label: Int
    @StringRes get() = when (this) {
        LinkKind.WIFI_DIRECT -> R.string.link_wifi_direct
        LinkKind.LAN -> R.string.link_lan
        LinkKind.HOTSPOT -> R.string.link_hotspot
        LinkKind.BLUETOOTH -> R.string.link_bluetooth
    }

val LinkKind.icon: Int
    @DrawableRes get() = when (this) {
        LinkKind.WIFI_DIRECT -> R.drawable.ic_link
        LinkKind.LAN -> R.drawable.ic_wifi
        LinkKind.HOTSPOT -> R.drawable.ic_hotspot
        LinkKind.BLUETOOTH -> R.drawable.ic_bluetooth
    }

val SessionState.label: Int
    @StringRes get() = when (this) {
        SessionState.Offline -> R.string.state_offline
        SessionState.Starting -> R.string.state_starting
        SessionState.Searching -> R.string.state_searching
        is SessionState.Connected -> R.string.state_connected
        SessionState.Reconnecting -> R.string.state_reconnecting
    }

val PeerState.label: Int
    @StringRes get() = when (this) {
        PeerState.CONNECTED -> R.string.peer_connected
        PeerState.WEAK -> R.string.peer_weak
        PeerState.LOST -> R.string.peer_lost
    }

private val AudioDeviceKind.label: Int
    @StringRes get() = when (this) {
        AudioDeviceKind.SPEAKER -> R.string.audio_speaker
        AudioDeviceKind.EARPIECE -> R.string.audio_earpiece
        AudioDeviceKind.BUILT_IN_MIC -> R.string.audio_builtin_mic
        AudioDeviceKind.WIRED -> R.string.audio_wired
        AudioDeviceKind.USB -> R.string.audio_usb
        AudioDeviceKind.BLUETOOTH -> R.string.audio_bluetooth
        AudioDeviceKind.OTHER -> R.string.audio_other
    }

val AudioDeviceKind.icon: Int
    @DrawableRes get() = when (this) {
        AudioDeviceKind.SPEAKER -> R.drawable.ic_speaker
        AudioDeviceKind.EARPIECE, AudioDeviceKind.BUILT_IN_MIC -> R.drawable.ic_phone
        AudioDeviceKind.WIRED, AudioDeviceKind.OTHER -> R.drawable.ic_headset
        AudioDeviceKind.USB -> R.drawable.ic_usb
        AudioDeviceKind.BLUETOOTH -> R.drawable.ic_bluetooth
    }

/** Bluetooth headsets are known by the name their owner recognises; everything else by its kind. */
fun AudioDevice.label(context: Context): String =
    if (kind == AudioDeviceKind.BLUETOOTH && name.isNotBlank()) name else context.getString(kind.label)

@Composable
fun AudioDevice.label(): String =
    if (kind == AudioDeviceKind.BLUETOOTH && name.isNotBlank()) name else stringResource(kind.label)

enum class Quality(@param:StringRes val label: Int) {
    GOOD(R.string.quality_good), FAIR(R.string.quality_fair), POOR(R.string.quality_poor)
}

/** Judged only from measured round trip, loss and silence. Null while nothing has been measured. */
fun qualityOf(peers: List<PeerInfo>): Quality? {
    val measured = peers.filter { it.rttMs != null }
    if (measured.isEmpty()) return null
    return measured.maxOf { p ->
        val loss = p.lossPercent ?: 0
        val rtt = p.rttMs ?: 0
        when {
            p.state == PeerState.WEAK || loss >= 12 || rtt >= 300 -> Quality.POOR
            loss >= 4 || rtt >= 120 -> Quality.FAIR
            else -> Quality.GOOD
        }
    }
}

enum class ProblemAction { REQUEST_PERMISSIONS, WIFI_SETTINGS, BLUETOOTH_SETTINGS, AUDIO_SETTINGS, CHANNELS, RECONNECT, DISMISS }

data class ProblemText(@param:StringRes val title: Int, @param:StringRes val body: Int, @param:StringRes val actionLabel: Int, val action: ProblemAction)

val Problem.text: ProblemText
    get() = when (this) {
        Problem.MIC_PERMISSION -> ProblemText(
            R.string.err_mic_permission_title, R.string.err_mic_permission_body, R.string.action_allow, ProblemAction.REQUEST_PERMISSIONS)
        Problem.NEARBY_PERMISSION -> ProblemText(
            R.string.err_nearby_permission_title, R.string.err_nearby_permission_body, R.string.action_allow, ProblemAction.REQUEST_PERMISSIONS)
        Problem.WIFI_OFF -> ProblemText(
            R.string.err_wifi_off_title, R.string.err_wifi_off_body, R.string.action_open_settings, ProblemAction.WIFI_SETTINGS)
        Problem.BLUETOOTH_OFF -> ProblemText(
            R.string.err_bluetooth_off_title, R.string.err_bluetooth_off_body, R.string.action_open_settings, ProblemAction.BLUETOOTH_SETTINGS)
        Problem.BLUETOOTH_PERMISSION -> ProblemText(
            R.string.err_bluetooth_permission_title, R.string.err_bluetooth_permission_body, R.string.action_allow, ProblemAction.REQUEST_PERMISSIONS)
        Problem.NO_LOCAL_NETWORK -> ProblemText(
            R.string.err_no_network_title, R.string.err_no_network_body, R.string.action_open_settings, ProblemAction.WIFI_SETTINGS)
        Problem.DISCOVERY_FAILED -> ProblemText(
            R.string.err_discovery_title, R.string.err_discovery_body, R.string.action_open_settings, ProblemAction.WIFI_SETTINGS)
        Problem.CONNECTION_TIMEOUT -> ProblemText(
            R.string.err_timeout_title, R.string.err_timeout_body, R.string.action_retry, ProblemAction.RECONNECT)
        Problem.WRONG_PASSWORD -> ProblemText(
            R.string.err_password_title, R.string.err_password_body, R.string.nav_channels, ProblemAction.CHANNELS)
        Problem.ROOM_FULL -> ProblemText(
            R.string.err_full_title, R.string.err_full_body, R.string.action_retry, ProblemAction.RECONNECT)
        Problem.NETWORK_CHANGED -> ProblemText(
            R.string.err_network_changed_title, R.string.err_network_changed_body, R.string.action_retry, ProblemAction.RECONNECT)
        Problem.AUDIO_DEVICE_LOST -> ProblemText(
            R.string.err_audio_lost_title, R.string.err_audio_lost_body, R.string.action_close, ProblemAction.DISMISS)
        Problem.AUDIO_UNAVAILABLE -> ProblemText(
            R.string.err_audio_title, R.string.err_audio_body, R.string.nav_settings, ProblemAction.AUDIO_SETTINGS)
        Problem.WIFI_DIRECT_UNSUPPORTED -> ProblemText(
            R.string.err_p2p_unsupported_title, R.string.err_p2p_unsupported_body, R.string.nav_settings, ProblemAction.AUDIO_SETTINGS)
    }

fun RadioMessage.text(context: Context): String = when (this) {
    is RadioMessage.Joined -> context.getString(R.string.msg_joined, name)
    is RadioMessage.Left -> context.getString(R.string.msg_left, name)
    is RadioMessage.Lost -> context.getString(R.string.msg_lost, name)
    is RadioMessage.PathChanged -> context.getString(R.string.msg_path, name, context.getString(kind.label))
    is RadioMessage.Preempted -> context.getString(R.string.msg_preempted, by)
    is RadioMessage.AudioLost -> context.getString(
        R.string.msg_audio_lost, old.label(context), new?.label(context) ?: context.getString(R.string.audio_speaker))
    RadioMessage.Busy -> context.getString(R.string.msg_busy)
    RadioMessage.TimeLimit -> context.getString(R.string.msg_time_limit)
    RadioMessage.InCall -> context.getString(R.string.msg_in_call)
}
