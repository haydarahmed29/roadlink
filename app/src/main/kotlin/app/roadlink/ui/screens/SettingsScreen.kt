package app.roadlink.ui.screens

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import app.roadlink.R
import app.roadlink.audio.AudioDevice
import app.roadlink.audio.AudioRoutes
import app.roadlink.core.session.LinkMode
import app.roadlink.data.AppSettings
import app.roadlink.data.DirectRole
import app.roadlink.data.TalkMode
import app.roadlink.data.ThemeMode
import app.roadlink.ui.components.ActionRow
import app.roadlink.ui.components.Choice
import app.roadlink.ui.components.ChoiceDialog
import app.roadlink.ui.components.Page
import app.roadlink.ui.components.Panel
import app.roadlink.ui.components.SectionTitle
import app.roadlink.ui.components.SliderRow
import app.roadlink.ui.components.SwitchRow
import app.roadlink.ui.components.ValueRow
import app.roadlink.ui.label
import app.roadlink.ui.theme.Space

const val MAX_NAME = 20

/** Null when the permission does not exist on this Android version. */
data class PermissionStatus(val microphone: Boolean, val nearby: Boolean?, val bluetooth: Boolean?, val notifications: Boolean?)

data class BuildDetails(val version: String, val build: String, val debug: Boolean, val codec: String)

class SettingsActions(
    val update: ((AppSettings) -> AppSettings) -> Unit = {},
    val setLanguage: (String?) -> Unit = {},
    val openDiagnostics: () -> Unit = {},
    val openLicenses: () -> Unit = {},
    val openSystemWifi: () -> Unit = {},
    val requestPermissions: () -> Unit = {},
)

private enum class Picker { NAME, LANGUAGE, THEME, INPUT, OUTPUT, QUALITY, TALK_MODE, LINK, ROLE, HOTSPOT }

@Composable
fun SettingsScreen(
    settings: AppSettings, language: String?, routes: AudioRoutes, permissions: PermissionStatus, build: BuildDetails, sessionId: String?,
    actions: SettingsActions,
) {
    var picker by rememberSaveable { mutableStateOf<Picker?>(null) }
    val voice = settings.voice
    fun updateVoice(change: (app.roadlink.audio.VoiceSettings) -> app.roadlink.audio.VoiceSettings) =
        actions.update { it.copy(voice = change(it.voice)) }

    Page(stringResource(R.string.nav_settings)) {
        SectionTitle(stringResource(R.string.settings_general))
        Panel {
            ActionRow(stringResource(R.string.set_name), settings.displayName, onClick = { picker = Picker.NAME })
            RowDivider()
            ActionRow(stringResource(R.string.set_language), languageLabel(language), onClick = { picker = Picker.LANGUAGE })
            RowDivider()
            ActionRow(stringResource(R.string.set_theme), themeLabel(settings.theme), onClick = { picker = Picker.THEME })
            RowDivider()
            SwitchRow(stringResource(R.string.set_haptics), stringResource(R.string.set_haptics_help), settings.haptics) { v -> actions.update { it.copy(haptics = v) } }
            RowDivider()
            SwitchRow(stringResource(R.string.set_autostart), stringResource(R.string.set_autostart_help), settings.startOnLaunch) { v -> actions.update { it.copy(startOnLaunch = v) } }
            RowDivider()
            SwitchRow(stringResource(R.string.set_keep_screen), stringResource(R.string.set_keep_screen_help), settings.keepScreenOn) { v -> actions.update { it.copy(keepScreenOn = v) } }
        }

        SectionTitle(stringResource(R.string.settings_audio))
        Panel {
            ActionRow(stringResource(R.string.talk_mode), talkLabel(settings.talkMode), onClick = { picker = Picker.TALK_MODE })
            RowDivider()
            ActionRow(stringResource(R.string.set_input), deviceLabel(settings.inputKey, routes.inputs), onClick = { picker = Picker.INPUT })
            RowDivider()
            ActionRow(stringResource(R.string.set_output), deviceLabel(settings.outputKey, routes.outputs), onClick = { picker = Picker.OUTPUT })
            RowDivider()
            SliderRow(stringResource(R.string.set_mic_gain), null, voice.micGainDb, -12..18, 1, { stringResource(R.string.value_db, it) }) { v -> updateVoice { it.copy(micGainDb = v) } }
            SliderRow(stringResource(R.string.set_playback_gain), null, voice.playbackGainDb, 0..12, 1, { stringResource(R.string.value_db, it) }) { v -> updateVoice { it.copy(playbackGainDb = v) } }
            RowDivider()
            EffectRow(R.string.set_noise, remember { NoiseSuppressor.isAvailable() }, voice.noiseSuppression) { v -> updateVoice { it.copy(noiseSuppression = v) } }
            EffectRow(R.string.set_echo, remember { AcousticEchoCanceler.isAvailable() }, voice.echoCancellation) { v -> updateVoice { it.copy(echoCancellation = v) } }
            EffectRow(R.string.set_agc, remember { AutomaticGainControl.isAvailable() }, voice.automaticGain) { v -> updateVoice { it.copy(automaticGain = v) } }
            SwitchRow(stringResource(R.string.set_filter), null, voice.voiceFilter) { v -> updateVoice { it.copy(voiceFilter = v) } }
            RowDivider()
            ActionRow(stringResource(R.string.set_quality), bitrateLabel(voice.maxBitrate) + "\n" + stringResource(R.string.set_quality_help), onClick = { picker = Picker.QUALITY })
            RowDivider()
            SwitchRow(stringResource(R.string.set_cues), stringResource(R.string.set_cues_help), voice.cueTones) { v -> updateVoice { it.copy(cueTones = v) } }
            RowDivider()
            SliderRow(stringResource(R.string.set_talk_limit), null, settings.talkLimitSeconds, 15..180, 15, { stringResource(R.string.value_seconds, it) }) { v -> actions.update { it.copy(talkLimitSeconds = v) } }
        }
        if (settings.talkMode == TalkMode.VOICE) {
            SectionTitle(stringResource(R.string.talk_voice))
            Panel {
                SliderRow(stringResource(R.string.set_vad_sensitivity), stringResource(R.string.set_vad_sensitivity_help), voice.vadSensitivity, 0..100, 5, { stringResource(R.string.value_percent, it) }) { v -> updateVoice { it.copy(vadSensitivity = v) } }
                SliderRow(stringResource(R.string.set_vad_gate), null, voice.vadGateDbfs, -70..-20, 2, { stringResource(R.string.value_dbfs, it) }) { v -> updateVoice { it.copy(vadGateDbfs = v) } }
                SliderRow(stringResource(R.string.set_vad_timeout), null, voice.vadTimeoutMs, 300..2500, 100, { stringResource(R.string.value_ms, it) }) { v -> updateVoice { it.copy(vadTimeoutMs = v) } }
            }
        }

        SectionTitle(stringResource(R.string.settings_network))
        Panel {
            ActionRow(stringResource(R.string.set_link_mode), linkLabel(settings.linkMode).first, onClick = { picker = Picker.LINK })
            if (settings.linkMode == LinkMode.AUTO || settings.linkMode == LinkMode.WIFI_DIRECT) {
                RowDivider()
                ActionRow(stringResource(R.string.set_p2p_role), roleLabel(settings.directRole).first, onClick = { picker = Picker.ROLE })
            }
            RowDivider()
            ActionRow(stringResource(R.string.set_hotspot), onClick = { picker = Picker.HOTSPOT })
            RowDivider()
            SwitchRow(stringResource(R.string.set_discovery), stringResource(R.string.set_discovery_help), settings.localDiscovery) { v -> actions.update { it.copy(localDiscovery = v) } }
            RowDivider()
            SwitchRow(stringResource(R.string.set_reconnect), stringResource(R.string.set_reconnect_help), settings.autoReconnect) { v -> actions.update { it.copy(autoReconnect = v) } }
            RowDivider()
            ActionRow(stringResource(R.string.set_diagnostics), stringResource(R.string.set_diagnostics_help), onClick = actions.openDiagnostics)
        }

        SectionTitle(stringResource(R.string.settings_privacy))
        Panel {
            PermissionRow(R.string.priv_mic, permissions.microphone, actions.requestPermissions)
            permissions.nearby?.let { RowDivider(); PermissionRow(R.string.priv_nearby, it, actions.requestPermissions) }
            permissions.bluetooth?.let { RowDivider(); PermissionRow(R.string.priv_bluetooth, it, actions.requestPermissions) }
            permissions.notifications?.let { RowDivider(); PermissionRow(R.string.priv_notifications, it, actions.requestPermissions) }
            RowDivider()
            ActionRow(stringResource(R.string.priv_encryption), stringResource(R.string.priv_encryption_value))
            RowDivider()
            ActionRow(stringResource(R.string.priv_session), (sessionId ?: stringResource(R.string.state_offline)) + "\n" + stringResource(R.string.priv_session_help))
            RowDivider()
            ActionRow(stringResource(R.string.priv_data), stringResource(R.string.priv_data_body))
        }

        SectionTitle(stringResource(R.string.settings_about))
        Panel {
            ValueRow(stringResource(R.string.about_version), build.version)
            ValueRow(stringResource(R.string.about_build), "${build.build}, " + stringResource(if (build.debug) R.string.about_build_debug else R.string.about_build_release))
            ValueRow(stringResource(R.string.about_codec), build.codec)
            ValueRow(stringResource(R.string.about_developer), stringResource(R.string.about_developer_value))
            RowDivider()
            ActionRow(stringResource(R.string.about_licenses), onClick = actions.openLicenses)
        }
    }

    val close = { picker = null }
    when (picker) {
        null -> Unit
        Picker.NAME -> NameDialog(settings.displayName, close) { v -> actions.update { it.copy(displayName = v) } }
        Picker.LANGUAGE -> ChoiceDialog(
            stringResource(R.string.set_language), listOf(null, "en", "id").map { Choice(it, languageLabel(it)) }, language, close, actions.setLanguage)
        Picker.THEME -> ChoiceDialog(
            stringResource(R.string.set_theme), ThemeMode.entries.map { Choice(it, themeLabel(it)) }, settings.theme, close) { v -> actions.update { it.copy(theme = v) } }
        Picker.TALK_MODE -> ChoiceDialog(
            stringResource(R.string.talk_mode), TalkMode.entries.map { Choice(it, talkLabel(it)) }, settings.talkMode, close) { v -> actions.update { it.copy(talkMode = v) } }
        Picker.INPUT -> DeviceDialog(R.string.set_input, routes.inputs, settings.inputKey, close) { v -> actions.update { it.copy(inputKey = v) } }
        Picker.OUTPUT -> DeviceDialog(R.string.set_output, routes.outputs, settings.outputKey, close) { v -> actions.update { it.copy(outputKey = v) } }
        Picker.QUALITY -> ChoiceDialog(
            stringResource(R.string.set_quality), listOf(12_000, 24_000, 32_000).map { Choice(it, bitrateLabel(it)) }, voice.maxBitrate, close) { v -> updateVoice { it.copy(maxBitrate = v) } }
        Picker.LINK -> ChoiceDialog(
            stringResource(R.string.set_link_mode), LinkMode.entries.map { linkLabel(it).let { (l, d) -> Choice(it, l, d) } }, settings.linkMode, close) { v -> actions.update { it.copy(linkMode = v) } }
        Picker.ROLE -> ChoiceDialog(
            stringResource(R.string.set_p2p_role), DirectRole.entries.map { roleLabel(it).let { (l, d) -> Choice(it, l, d) } }, settings.directRole, close) { v -> actions.update { it.copy(directRole = v) } }
        Picker.HOTSPOT -> HotspotDialog(close, actions.openSystemWifi)
    }
}

@Composable
private fun EffectRow(title: Int, available: Boolean, checked: Boolean, onChange: (Boolean) -> Unit) = SwitchRow(
    stringResource(title), if (available) null else stringResource(R.string.set_unsupported), checked && available, available, onChange,
)

@Composable
private fun PermissionRow(title: Int, granted: Boolean, onRequest: () -> Unit) = ActionRow(
    stringResource(title), stringResource(if (granted) R.string.granted else R.string.denied),
    trailing = { if (!granted) TextButton(onRequest) { Text(stringResource(R.string.action_allow)) } },
)

@Composable
private fun DeviceDialog(title: Int, devices: List<AudioDevice>, selected: String?, onDismiss: () -> Unit, onSelect: (String?) -> Unit) = ChoiceDialog(
    stringResource(title),
    listOf(Choice<String?>(null, stringResource(R.string.option_auto), stringResource(R.string.set_input_auto_help))) + devices.map { Choice(it.key, it.label()) },
    selected, onDismiss, onSelect,
)

@Composable
private fun NameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.set_name)) },
        text = {
            OutlinedTextField(
                name, { name = it.take(MAX_NAME) }, Modifier.fillMaxWidth(), singleLine = true,
                supportingText = { Text(stringResource(R.string.set_name_help)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
        },
        confirmButton = { TextButton({ onSave(name.trim()); onDismiss() }, enabled = name.isNotBlank()) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun HotspotDialog(onDismiss: () -> Unit, onOpenSettings: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.hotspot_title)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            listOf(R.string.hotspot_step1, R.string.hotspot_step2, R.string.hotspot_step3).forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text("${i + 1}", style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(step), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            }
            Text(stringResource(R.string.hotspot_note), Modifier.padding(top = Space.xs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },
    confirmButton = { TextButton({ onOpenSettings(); onDismiss() }) { Text(stringResource(R.string.action_open_settings)) } },
    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_close)) } },
)

@Composable
private fun deviceLabel(key: String?, devices: List<AudioDevice>): String =
    devices.firstOrNull { it.key == key }?.label() ?: stringResource(R.string.option_auto)

@Composable
private fun languageLabel(tag: String?) = stringResource(
    when (tag) { "en" -> R.string.language_en; "id" -> R.string.language_id; else -> R.string.language_system },
)

@Composable
private fun themeLabel(t: ThemeMode) = stringResource(
    when (t) { ThemeMode.DARK -> R.string.theme_dark; ThemeMode.LIGHT -> R.string.theme_light; ThemeMode.SYSTEM -> R.string.theme_system },
)

@Composable
private fun talkLabel(t: TalkMode) = stringResource(
    when (t) { TalkMode.HOLD -> R.string.ptt_hold; TalkMode.TAP -> R.string.ptt_tap; TalkMode.VOICE -> R.string.talk_voice },
)

@Composable
private fun bitrateLabel(b: Int) = stringResource(
    when { b <= 12_000 -> R.string.quality_low; b <= 24_000 -> R.string.quality_normal; else -> R.string.quality_high },
)

@Composable
private fun linkLabel(m: LinkMode): Pair<String, String> = when (m) {
    LinkMode.AUTO -> stringResource(R.string.mode_auto) to stringResource(R.string.mode_auto_help)
    LinkMode.WIFI_DIRECT -> stringResource(R.string.mode_wifi_direct) to stringResource(R.string.mode_wifi_direct_help)
    LinkMode.LOCAL_NETWORK -> stringResource(R.string.mode_local) to stringResource(R.string.mode_local_help)
    LinkMode.BLUETOOTH -> stringResource(R.string.mode_bluetooth) to stringResource(R.string.mode_bluetooth_help)
}

@Composable
private fun roleLabel(r: DirectRole): Pair<String, String> = when (r) {
    DirectRole.AUTO -> stringResource(R.string.role_auto) to stringResource(R.string.role_auto_help)
    DirectRole.HOST -> stringResource(R.string.role_host) to stringResource(R.string.role_host_help)
    DirectRole.JOIN -> stringResource(R.string.role_join) to stringResource(R.string.role_join_help)
}
