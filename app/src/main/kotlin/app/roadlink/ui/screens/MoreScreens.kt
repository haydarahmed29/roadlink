package app.roadlink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.roadlink.R
import app.roadlink.audio.AudioRoutes
import app.roadlink.audio.EffectStatus
import app.roadlink.core.session.SessionState
import app.roadlink.radio.RadioState
import app.roadlink.ui.components.ActionRow
import app.roadlink.ui.components.EmptyNote
import app.roadlink.ui.components.Page
import app.roadlink.ui.components.Panel
import app.roadlink.ui.components.PrimaryButton
import app.roadlink.ui.components.SectionTitle
import app.roadlink.ui.components.ValueRow
import app.roadlink.ui.label
import app.roadlink.ui.theme.Space

data class AudioDiagnostics(val codec: String, val bitrate: Int, val bufferMs: Int, val effects: EffectStatus?)

@Composable
fun DiagnosticsScreen(state: RadioState, routes: AudioRoutes, audio: AudioDiagnostics, onBack: () -> Unit) {
    val connected = state.mesh.connected
    @Composable fun ms(v: Int?) = v?.let { stringResource(R.string.value_ms, it) }
    @Composable fun percent(v: Int?) = v?.let { stringResource(R.string.value_percent, it) }
    Page(stringResource(R.string.diag_title), onBack = onBack) {
        SectionTitle(stringResource(R.string.diag_connection))
        Panel {
            val none = stringResource(R.string.not_available)
            ValueRow(stringResource(R.string.diag_status), stringResource(state.session.label))
            ValueRow(stringResource(R.string.diag_network), (state.session as? SessionState.Connected)?.let { stringResource(it.kind.label) } ?: none)
            ValueRow(stringResource(R.string.diag_address), state.localAddress ?: none)
            ValueRow(stringResource(R.string.diag_peers), connected.size.toString())
            ValueRow(stringResource(R.string.diag_rtt), ms(connected.mapNotNull { it.rttMs }.maxOrNull()))
            ValueRow(stringResource(R.string.diag_jitter), ms(connected.mapNotNull { it.jitterMs }.maxOrNull()))
            ValueRow(stringResource(R.string.diag_loss), percent(connected.mapNotNull { it.lossPercent }.maxOrNull()))
            ValueRow(stringResource(R.string.diag_loss_reported), percent(state.mesh.bitrateLossPercent))
        }
        SectionTitle(stringResource(R.string.diag_members))
        if (connected.isEmpty()) Panel { EmptyNote(stringResource(R.string.devices_none_connected)) }
        connected.forEach { p ->
            Panel(Modifier.padding(bottom = Space.s)) {
                ActionRow(p.name, stringResource(p.kind.label))
                ValueRow(stringResource(R.string.diag_rtt), ms(p.rttMs))
                ValueRow(stringResource(R.string.diag_jitter), ms(p.jitterMs))
                ValueRow(stringResource(R.string.diag_loss), percent(p.lossPercent))
            }
        }
        SectionTitle(stringResource(R.string.diag_audio))
        Panel {
            val none = stringResource(R.string.not_available)
            ValueRow(stringResource(R.string.diag_input), routes.activeInput?.label() ?: none)
            ValueRow(stringResource(R.string.diag_output), routes.activeOutput?.label() ?: none)
            ValueRow(stringResource(R.string.diag_codec), stringResource(R.string.diag_codec_value, audio.codec))
            ValueRow(stringResource(R.string.diag_bitrate), stringResource(R.string.value_kbps, audio.bitrate / 1000))
            ValueRow(stringResource(R.string.diag_buffer), stringResource(R.string.value_ms, audio.bufferMs))
            ValueRow(
                stringResource(R.string.diag_effects),
                audio.effects?.let { e ->
                    listOfNotNull(
                        stringResource(R.string.effect_echo).takeIf { _ -> e.echoCanceler },
                        stringResource(R.string.effect_noise).takeIf { _ -> e.noiseSuppressor },
                        stringResource(R.string.effect_gain).takeIf { _ -> e.gainControl },
                    ).joinToString(", ").ifEmpty { stringResource(R.string.effect_none) }
                } ?: stringResource(R.string.diag_effects_unknown),
            )
        }
    }
}

@Composable
fun OnboardingScreen(initialName: String, needsLocation: Boolean, needsBluetooth: Boolean, needsNotifications: Boolean, onContinue: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.xl),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            Icon(painterResource(R.drawable.ic_mark), null, Modifier.size(56.dp))
            Text(stringResource(R.string.tagline), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.onb_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.onb_body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                name, { name = it.take(MAX_NAME) }, Modifier.fillMaxWidth().padding(top = Space.m), singleLine = true,
                label = { Text(stringResource(R.string.onb_name)) },
                supportingText = { Text(stringResource(if (name.isBlank()) R.string.onb_name_required else R.string.set_name_help)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            Panel {
                ActionRow(stringResource(R.string.onb_mic), stringResource(R.string.onb_mic_why), R.drawable.ic_mic)
                RowDivider()
                if (needsLocation) ActionRow(stringResource(R.string.onb_location), stringResource(R.string.onb_location_why), R.drawable.ic_link)
                else ActionRow(stringResource(R.string.onb_nearby), stringResource(R.string.onb_nearby_why), R.drawable.ic_link)
                if (needsBluetooth) { RowDivider(); ActionRow(stringResource(R.string.onb_bluetooth), stringResource(R.string.onb_bluetooth_why), R.drawable.ic_bluetooth) }
                if (needsNotifications) { RowDivider(); ActionRow(stringResource(R.string.onb_notifications), stringResource(R.string.onb_notifications_why), R.drawable.ic_info) }
            }
            PrimaryButton(stringResource(R.string.onb_continue), Modifier.fillMaxWidth().padding(top = Space.s), enabled = name.isNotBlank()) { onContinue(name.trim()) }
        }
    }
}

private class License(val name: String, val terms: String)

/** Names and licence identifiers are proper nouns and are not translated. */
private val LICENSES = listOf(
    License("Opus Interactive Audio Codec 1.4", "BSD-3-Clause, Xiph.Org, Skype Limited, Octasic, Jean-Marc Valin, Timothy B. Terriberry, CSIRO, Gregory Maxwell, Mark Borgerding, Erik de Castro Lopo"),
    License("AndroidX, Jetpack Compose, Material 3, CameraX", "Apache-2.0, The Android Open Source Project"),
    License("Kotlin, kotlinx.coroutines", "Apache-2.0, JetBrains"),
    License("ZXing", "Apache-2.0, ZXing authors"),
    License("Material Symbols", "Apache-2.0, Google"),
    License("Overpass", "OFL-1.1, Red Hat, Delve Fonts"),
)

@Composable
fun LicensesScreen(fullTexts: String, onBack: () -> Unit) = Page(stringResource(R.string.about_licenses), onBack = onBack) {
    Panel(Modifier.padding(top = Space.m)) {
        LICENSES.forEachIndexed { i, l ->
            if (i > 0) RowDivider()
            ActionRow(l.name, l.terms)
        }
    }
    // The Opus and Overpass licences ask for their full text to accompany copies.
    Text(fullTexts, Modifier.padding(top = Space.xl), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
