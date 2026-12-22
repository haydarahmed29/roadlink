package app.roadlink.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.roadlink.R
import app.roadlink.connectivity.NearbyDevice
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.PeerInfo
import app.roadlink.core.mesh.PeerState
import app.roadlink.radio.RadioState
import app.roadlink.ui.components.ActionRow
import app.roadlink.ui.components.EmptyNote
import app.roadlink.ui.components.Page
import app.roadlink.ui.components.Panel
import app.roadlink.ui.components.PrimaryButton
import app.roadlink.ui.components.SecondaryButton
import app.roadlink.ui.components.SectionTitle
import app.roadlink.ui.components.StateDot
import app.roadlink.ui.icon
import app.roadlink.ui.label
import app.roadlink.ui.theme.RoadTheme
import app.roadlink.ui.theme.Space
import kotlinx.coroutines.delay

class DevicesActions(
    val scan: () -> Unit = {},
    val connect: (NearbyDevice) -> Unit = {},
    val disconnectGroup: () -> Unit = {},
    val turnOn: () -> Unit = {},
    val scanQr: () -> Unit = {},
    val enterCode: () -> Unit = {},
    val openHotspotHelp: () -> Unit = {},
)

@Composable
fun DevicesScreen(state: RadioState, actions: DevicesActions) {
    var scanning by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.isOn) { if (state.isOn) { actions.scan(); scanning = true } }
    LaunchedEffect(scanning) { if (scanning) { delay(8_000); scanning = false } }
    LaunchedEffect(connecting) { if (connecting != null) { delay(15_000); connecting = null } }

    Page(stringResource(R.string.nav_devices)) {
        Row(Modifier.fillMaxWidth().padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            SecondaryButton(stringResource(R.string.devices_scan_qr), Modifier.weight(1f), R.drawable.ic_qr_scan, onClick = actions.scanQr)
            SecondaryButton(stringResource(R.string.devices_add), Modifier.weight(1f), R.drawable.ic_keyboard, onClick = actions.enterCode)
        }

        SectionTitle(stringResource(R.string.devices_on_channel))
        Panel {
            val peers = state.mesh.peers
            when {
                !state.isOn -> Column(Modifier.padding(Space.l)) {
                    Text(stringResource(R.string.devices_radio_off), style = MaterialTheme.typography.bodyLarge)
                    PrimaryButton(stringResource(R.string.radio_go_on_air), Modifier.padding(top = Space.m), R.drawable.ic_power, enabled = true, onClick = actions.turnOn)
                }
                peers.isEmpty() -> EmptyNote(stringResource(R.string.devices_none_connected))
                else -> peers.forEachIndexed { i, p ->
                    if (i > 0) RowDivider()
                    PeerRow(p, peers)
                }
            }
        }

        state.directHost?.let { host ->
            SectionTitle(stringResource(R.string.devices_link_group))
            Panel {
                ActionRow(
                    stringResource(R.string.link_wifi_direct),
                    stringResource(if (host) R.string.devices_group_host else R.string.devices_group_member),
                    R.drawable.ic_link,
                    trailing = { TextButton(actions.disconnectGroup) { Text(stringResource(R.string.action_disconnect)) } },
                )
            }
        }

        if (state.isOn) {
            SectionTitle(stringResource(R.string.devices_nearby)) {
                if (scanning) CircularProgressIndicator(Modifier.padding(end = Space.m).size(20.dp), strokeWidth = 2.dp)
                TextButton({ scanning = true; actions.scan() }, enabled = !scanning) {
                    Text(stringResource(if (scanning) R.string.devices_scanning else R.string.devices_scan))
                }
            }
            Panel {
                if (state.nearby.isEmpty()) EmptyNote(stringResource(R.string.devices_none_nearby))
                state.nearby.forEachIndexed { i, d ->
                    if (i > 0) RowDivider()
                    NearbyRow(d, connecting == d.id) { connecting = d.id; actions.connect(d) }
                }
            }
        }

        if (state.pairedPhones.isNotEmpty()) {
            SectionTitle(stringResource(R.string.devices_paired))
            Panel {
                state.pairedPhones.forEachIndexed { i, d ->
                    if (i > 0) RowDivider()
                    ActionRow(d.name, stringResource(R.string.link_bluetooth), R.drawable.ic_phone, trailing = {
                        ConnectButton(connecting == d.id) { connecting = d.id; actions.connect(d) }
                    })
                }
            }
        }

        SectionTitle(stringResource(R.string.link_hotspot))
        Panel { ActionRow(stringResource(R.string.set_hotspot), icon = R.drawable.ic_hotspot, onClick = actions.openHotspotHelp) }
    }
}

@Composable
internal fun RowDivider() = HorizontalDivider(Modifier.padding(horizontal = Space.l), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
internal fun PeerRow(peer: PeerInfo, all: List<PeerInfo>) {
    val details = buildList {
        add(stringResource(peer.state.label))
        if (peer.state != PeerState.LOST) {
            val relay = peer.relayedBy?.let { id -> all.firstOrNull { it.id == id }?.name }
            add(if (relay != null) stringResource(R.string.peer_relayed, relay) else stringResource(peer.kind.label))
            peer.rttMs?.let { add(stringResource(R.string.metric_rtt, it)) }
            peer.lossPercent?.takeIf { it > 0 }?.let { add(stringResource(R.string.metric_loss, it)) }
        }
    }
    ActionRow(peer.name, details.joinToString(", "), peer.kind.icon, trailing = {
        StateDot(
            when (peer.state) {
                PeerState.CONNECTED -> RoadTheme.signals.receive
                PeerState.WEAK -> MaterialTheme.colorScheme.onSurfaceVariant
                PeerState.LOST -> MaterialTheme.colorScheme.error
            },
            filled = peer.state == PeerState.CONNECTED,
        )
    })
}

@Composable
private fun NearbyRow(device: NearbyDevice, connecting: Boolean, onConnect: () -> Unit) {
    val relation = stringResource(if (device.sameChannel) R.string.devices_same_channel else R.string.devices_other_channel).replaceFirstChar(Char::lowercase)
    val detail = "${stringResource(device.kind.label)}, $relation" +
        if (device.sameChannel) "" else "\n" + stringResource(R.string.devices_other_channel_hint)
    // A phone on another channel cannot be joined without its code, so there is nothing to press.
    val canConnect = device.sameChannel && (device.kind != LinkKind.WIFI_DIRECT || device.hardwareAddress != null)
    ActionRow(device.name, detail, device.kind.icon, trailing = { if (canConnect) ConnectButton(connecting, onConnect) })
}

@Composable
private fun ConnectButton(connecting: Boolean, onClick: () -> Unit) {
    TextButton(onClick, enabled = !connecting) {
        Text(stringResource(if (connecting) R.string.devices_connecting else R.string.action_connect))
    }
}
