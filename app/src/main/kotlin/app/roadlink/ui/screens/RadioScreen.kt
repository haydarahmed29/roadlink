package app.roadlink.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.roadlink.R
import app.roadlink.audio.AudioDevice
import app.roadlink.core.session.SessionState
import app.roadlink.data.Channel
import app.roadlink.data.TalkMode
import app.roadlink.radio.RadioState
import app.roadlink.ui.Quality
import app.roadlink.ui.components.PrimaryButton
import app.roadlink.ui.components.ProblemCard
import app.roadlink.ui.components.SecondaryButton
import app.roadlink.ui.components.StateDot
import app.roadlink.ui.components.TalkButton
import app.roadlink.ui.components.TalkVisual
import app.roadlink.ui.icon
import app.roadlink.ui.label
import app.roadlink.ui.qualityOf
import app.roadlink.ui.theme.RoadTheme
import app.roadlink.ui.theme.Space

class RadioActions(
    val togglePower: () -> Unit = {},
    val press: () -> Unit = {},
    val release: () -> Unit = {},
    val toggleTalk: () -> Unit = {},
    val reconnect: () -> Unit = {},
    val setTalkMode: (TalkMode) -> Unit = {},
    val problemAction: () -> Unit = {},
    val dismissProblem: () -> Unit = {},
    val openChannels: () -> Unit = {},
    val openDevices: () -> Unit = {},
    val openAudio: () -> Unit = {},
    val createChannel: () -> Unit = {},
    val joinChannel: () -> Unit = {},
)

@Composable
fun RadioScreen(
    state: RadioState,
    channel: Channel?,
    talkMode: TalkMode,
    output: AudioDevice?,
    microphoneOpen: Boolean,
    level: () -> Float,
    actions: RadioActions,
) {
    if (channel == null) return NoChannel(actions)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = maxHeight
        val width = maxWidth
        if (maxWidth > maxHeight && maxHeight < 560.dp) {
            Row(Modifier.fillMaxSize().padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Header(state, actions)
                    ChannelBlock(state, channel, actions)
                    state.problem?.let { ProblemCard(it, actions.problemAction, actions.dismissProblem) }
                    Readouts(state, output, microphoneOpen, actions)
                    TalkModePicker(talkMode, actions.setTalkMode)
                }
                // The button takes the height that is left, minus the reconnect action when that is shown.
                val side = if (state.session == SessionState.Reconnecting) screen - 84.dp else screen - 16.dp
                Box(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) { Talk(state, talkMode, level, actions, Modifier, Modifier.size(minOf(side, width * 0.5f))) }
            }
        } else {
            Column(
                Modifier.align(Alignment.TopCenter).widthIn(max = 560.dp).fillMaxWidth().heightIn(min = screen)
                    .verticalScroll(rememberScrollState()).padding(horizontal = Space.l).padding(top = Space.s, bottom = Space.l),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Header(state, actions)
                Spacer(Modifier.height(Space.l))
                ChannelBlock(state, channel, actions)
                state.problem?.let {
                    Spacer(Modifier.height(Space.m))
                    ProblemCard(it, actions.problemAction, actions.dismissProblem)
                }
                Spacer(Modifier.height(Space.xl))
                Talk(state, talkMode, level, actions, Modifier.fillMaxWidth(), Modifier.size(minOf(minOf(360.dp, width - Space.l * 2), maxOf(screen * 0.5f, 240.dp))))
                Spacer(Modifier.height(Space.xl))
                TalkModePicker(talkMode, actions.setTalkMode)
                Spacer(Modifier.height(Space.l))
                Readouts(state, output, microphoneOpen, actions)
            }
        }
    }
}

@Composable
private fun Header(state: RadioState, actions: RadioActions) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.touch), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
        // With enlarged text the mark alone stands for the name, so the power button stays readable.
        if (LocalDensity.current.fontScale <= 1.3f) Text(stringResource(R.string.app_name), Modifier.padding(start = Space.s).weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1)
        else Spacer(Modifier.weight(1f))
        val label = stringResource(if (state.isOn) R.string.radio_go_off_air else R.string.radio_go_on_air)
        if (state.isOn) SecondaryButton(stringResource(R.string.notif_off), Modifier.semantics { contentDescription = label }, R.drawable.ic_power, onClick = actions.togglePower)
        else PrimaryButton(label, icon = R.drawable.ic_power, onClick = actions.togglePower)
    }
}

@Composable
private fun ChannelBlock(state: RadioState, channel: Channel, actions: RadioActions) {
    val signals = RoadTheme.signals
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = actions.openChannels),
    ) {
        Text(channel.name, style = MaterialTheme.typography.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            val session = state.session
            StateDot(
                color = when (session) {
                    is SessionState.Connected -> signals.receive
                    SessionState.Reconnecting -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                filled = session is SessionState.Connected,
            )
            Text(
                if (session is SessionState.Connected) pluralStringResource(R.plurals.people_connected, session.peers, session.peers)
                else stringResource(session.label),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        val names = state.mesh.connected.map { it.name }
        if (names.isNotEmpty()) {
            Text(
                names.joinToString(", "), Modifier.padding(top = Space.xs), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Talk(state: RadioState, mode: TalkMode, level: () -> Float, actions: RadioActions, modifier: Modifier, button: Modifier) {
    val talker = state.talkerName
    val visual = when {
        state.transmitting -> TalkVisual.TRANSMITTING
        state.mesh.talker != null && talker != null -> TalkVisual.RECEIVING
        state.session is SessionState.Connected -> if (mode == TalkMode.VOICE) TalkVisual.LISTENING else TalkVisual.IDLE
        state.session == SessionState.Reconnecting -> TalkVisual.RECONNECTING
        state.isOn -> TalkVisual.WAITING
        else -> TalkVisual.OFF
    }
    val idleTitle = when (mode) {
        TalkMode.HOLD -> R.string.ptt_hold
        TalkMode.TAP -> R.string.ptt_tap
        TalkMode.VOICE -> R.string.ptt_voice
    }
    val (title, hint) = when (visual) {
        TalkVisual.TRANSMITTING -> stringResource(R.string.ptt_transmitting) to stringResource(
            when (mode) {
                TalkMode.HOLD -> R.string.ptt_release_to_stop
                TalkMode.TAP -> R.string.ptt_tap_to_stop
                TalkMode.VOICE -> R.string.ptt_pause_to_stop
            },
        )
        TalkVisual.RECEIVING -> stringResource(R.string.ptt_receiving, talker.orEmpty()) to ""
        TalkVisual.LISTENING -> stringResource(idleTitle) to stringResource(if (state.listening) R.string.ptt_voice_hint else R.string.ptt_mic_closed)
        TalkVisual.IDLE -> stringResource(idleTitle) to stringResource(R.string.ptt_mic_closed)
        TalkVisual.WAITING -> stringResource(R.string.ptt_waiting) to stringResource(R.string.ptt_waiting_hint)
        TalkVisual.RECONNECTING -> stringResource(R.string.state_reconnecting) to stringResource(R.string.ptt_reconnect_hint)
        TalkVisual.OFF -> stringResource(R.string.state_offline) to stringResource(R.string.ptt_off_hint)
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        TalkButton(visual, mode, title, hint, level, actions.press, actions.release, actions.toggleTalk, button)
        if (visual == TalkVisual.RECONNECTING) {
            PrimaryButton(stringResource(R.string.ptt_reconnect), Modifier.padding(top = Space.m), R.drawable.ic_refresh, onClick = actions.reconnect)
        }
    }
}

@Composable
private fun TalkModePicker(selected: TalkMode, onSelect: (TalkMode) -> Unit) {
    val label = stringResource(R.string.talk_mode)
    val options = listOf(TalkMode.HOLD to R.string.talk_hold, TalkMode.TAP to R.string.talk_tap, TalkMode.VOICE to R.string.talk_voice)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics { contentDescription = label }) {
        options.forEachIndexed { i, (mode, text) ->
            SegmentedButton(
                selected == mode, { onSelect(mode) },
                SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.medium),
                Modifier.heightIn(min = 52.dp).fillMaxHeight(), icon = {},
                label = { Text(stringResource(text), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) },
            )
        }
    }
}

/** Four plain readouts. Values are measured or reported by Android; otherwise the field says so. */
@Composable
private fun Readouts(state: RadioState, output: AudioDevice?, microphoneOpen: Boolean, actions: RadioActions) {
    val session = state.session
    val quality = qualityOf(state.mesh.connected)
    val network = (session as? SessionState.Connected)?.kind
    // Side by side while there is room, two by two when the text is enlarged.
    val large = LocalDensity.current.fontScale > 1.3f
    @Composable
    fun ColumnScope.pair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
        if (large) { first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth()) }
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.l)) { first(Modifier.weight(1f)); second(Modifier.weight(1f)) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        pair(
            { m -> Readout(network?.icon ?: R.drawable.ic_wifi, stringResource(R.string.label_network), stringResource(network?.label ?: R.string.not_available), m, actions.openDevices) },
            { m ->
                Readout(
                    R.drawable.ic_monitoring, stringResource(R.string.label_quality),
                    when {
                        network == null -> stringResource(R.string.not_available)
                        quality == null -> stringResource(R.string.quality_unknown)
                        else -> stringResource(quality.label)
                    },
                    m, actions.openDevices, warn = quality == Quality.POOR,
                )
            },
        )
        pair(
            { m -> Readout(output?.kind?.icon ?: R.drawable.ic_speaker, stringResource(R.string.label_audio), output?.label() ?: stringResource(R.string.not_available), m, actions.openAudio) },
            { m ->
                Readout(
                    if (microphoneOpen) R.drawable.ic_mic else R.drawable.ic_mic_off, stringResource(R.string.label_mic),
                    stringResource(if (microphoneOpen) R.string.mic_open else R.string.mic_closed), m, actions.openAudio, live = microphoneOpen,
                )
            },
        )
    }
}

@Composable
private fun Readout(icon: Int, label: String, value: String, modifier: Modifier, onClick: () -> Unit, warn: Boolean = false, live: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = Space.touch),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = when { live -> scheme.primary; warn -> scheme.error; else -> scheme.onSurfaceVariant })
        Column {
            Text(label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (warn) scheme.error else scheme.onSurface)
        }
    }
}

@Composable
private fun NoChannel(actions: RadioActions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.xl),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.size(88.dp), tint = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(R.string.radio_no_channel_title), Modifier.padding(top = Space.xl), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.radio_no_channel_body), Modifier.padding(top = Space.s, bottom = Space.xl).widthIn(max = 360.dp),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        PrimaryButton(stringResource(R.string.channels_create), Modifier.widthIn(max = 360.dp).fillMaxWidth(), R.drawable.ic_add, onClick = actions.createChannel)
        SecondaryButton(stringResource(R.string.channels_join), Modifier.padding(top = Space.m).widthIn(max = 360.dp).fillMaxWidth(), R.drawable.ic_login, onClick = actions.joinChannel)
    }
}
