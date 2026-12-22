package app.roadlink

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.roadlink.core.channel.ChannelInvite
import app.roadlink.core.session.SessionState
import app.roadlink.data.AppSettings
import app.roadlink.data.Channel
import app.roadlink.data.ChannelList
import app.roadlink.ui.screens.ChannelDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as RoadLinkApp).container
    val radio = container.radio

    /** Null until loaded from disk, so the first frame never flashes the wrong screen or theme. */
    val settings: StateFlow<AppSettings?> = container.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val channels: StateFlow<ChannelList?> = container.channels.channels.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val dialog = MutableStateFlow<ChannelDialog?>(null)
    private var autoStarted = false

    fun update(change: (AppSettings) -> AppSettings) { viewModelScope.launch { container.settings.update(change) } }

    fun togglePower() {
        if (radio.state.value.isOn) radio.stop() else turnOn()
    }

    fun turnOn() { channels.value?.active?.let(radio::start) ?: run { dialog.value = ChannelDialog.Create } }

    fun autoStart() {
        if (autoStarted) return
        autoStarted = true
        viewModelScope.launch {
            val s = container.settings.settings.first()
            val active = container.channels.channels.first().active
            if (s.onboarded && s.startOnLaunch && active != null && radio.state.value.session == SessionState.Offline) radio.start(active)
        }
    }

    /** Creates, joins or edits a channel, and moves a running radio onto it when keys changed. */
    fun save(channel: Channel) {
        viewModelScope.launch {
            container.channels.update { list ->
                if (list.channels.any { it.code == channel.code } && list.activeCode != channel.code.raw) list.replace(channel).copy(activeCode = channel.code.raw)
                else if (list.channels.any { it.code == channel.code }) list.replace(channel)
                else list.with(channel)
            }
            if (radio.state.value.isOn) radio.start(channel)
        }
    }

    fun activate(channel: Channel) = save(channel)

    fun leave(channel: Channel) {
        viewModelScope.launch {
            if (radio.state.value.channel?.code == channel.code) radio.stop()
            container.channels.update { it.without(channel.code) }
        }
    }

    fun handleLink(uri: String?) {
        uri?.let(ChannelInvite::parse)?.let(::openInvite)
    }

    fun openInvite(invite: ChannelInvite) { dialog.value = ChannelDialog.Join(invite) }
}
