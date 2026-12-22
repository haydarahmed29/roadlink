package app.roadlink.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.roadlink.R
import app.roadlink.core.channel.ChannelInvite
import app.roadlink.core.channel.RoomCode
import app.roadlink.data.Channel
import app.roadlink.data.ChannelList
import app.roadlink.radio.RadioState
import app.roadlink.ui.components.ActionRow
import app.roadlink.ui.components.EmptyNote
import app.roadlink.ui.components.Page
import app.roadlink.ui.components.Panel
import app.roadlink.ui.components.PrimaryButton
import app.roadlink.ui.components.SecondaryButton
import app.roadlink.ui.components.SectionTitle
import app.roadlink.ui.theme.Space
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Dialogs are opened from several screens, so they are described by data and shown by the root. */
sealed interface ChannelDialog {
    data object Create : ChannelDialog
    data class Join(val invite: ChannelInvite?) : ChannelDialog
    data class Invite(val channel: Channel) : ChannelDialog
    data class Rename(val channel: Channel) : ChannelDialog
    data class Password(val channel: Channel) : ChannelDialog
    data class Leave(val channel: Channel) : ChannelDialog
}

class ChannelsActions(
    val open: (ChannelDialog) -> Unit = {},
    val activate: (Channel) -> Unit = {},
    val scanQr: () -> Unit = {},
)

@Composable
fun ChannelsScreen(list: ChannelList, state: RadioState, actions: ChannelsActions) {
    Page(stringResource(R.string.nav_channels)) {
        val active = list.active
        if (active == null) {
            Text(stringResource(R.string.channels_empty_title), Modifier.padding(top = Space.xl), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.channels_empty_body), Modifier.padding(top = Space.xs, bottom = Space.l),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            SectionTitle(stringResource(R.string.channels_active))
            Panel {
                Column(Modifier.padding(Space.l)) {
                    Text(active.name, style = MaterialTheme.typography.headlineMedium)
                    Text(
                        stringResource(R.string.channels_room_code), Modifier.padding(top = Space.m),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer { Text(active.code.formatted, style = MaterialTheme.typography.headlineSmall.copy(letterSpacing = 1.sp)) }
                    if (active.password.isNotEmpty()) {
                        Row(Modifier.padding(top = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            Icon(painterResource(R.drawable.ic_lock), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.channels_password_set), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    PrimaryButton(stringResource(R.string.channels_invite), Modifier.padding(top = Space.l).fillMaxWidth(), R.drawable.ic_qr) {
                        actions.open(ChannelDialog.Invite(active))
                    }
                }
                RowDivider()
                ActionRow(stringResource(R.string.channels_rename), icon = R.drawable.ic_edit, onClick = { actions.open(ChannelDialog.Rename(active)) })
                RowDivider()
                ActionRow(stringResource(R.string.channels_password_change), icon = R.drawable.ic_lock, onClick = { actions.open(ChannelDialog.Password(active)) })
                RowDivider()
                ActionRow(stringResource(R.string.channels_leave), icon = R.drawable.ic_logout, onClick = { actions.open(ChannelDialog.Leave(active)) })
            }
            SectionTitle(stringResource(R.string.channels_participants))
            Panel {
                val peers = state.mesh.peers
                if (peers.isEmpty()) EmptyNote(stringResource(R.string.devices_none_connected))
                else {
                    ActionRow(stringResource(R.string.you), icon = R.drawable.ic_person)
                    peers.forEach { RowDivider(); PeerRow(it, peers) }
                }
            }
        }

        val others = list.channels.filter { it != active }
        if (others.isNotEmpty()) {
            SectionTitle(stringResource(R.string.channels_saved))
            Panel {
                others.forEachIndexed { i, c ->
                    if (i > 0) RowDivider()
                    ActionRow(c.name, c.code.formatted, trailing = {
                        TextButton({ actions.activate(c) }) { Text(stringResource(R.string.channels_switch)) }
                    })
                }
            }
        }

        Column(Modifier.padding(top = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            val create = { actions.open(ChannelDialog.Create) }
            if (active == null) PrimaryButton(stringResource(R.string.channels_create), Modifier.fillMaxWidth(), R.drawable.ic_add, onClick = create)
            else SecondaryButton(stringResource(R.string.channels_create), Modifier.fillMaxWidth(), R.drawable.ic_add, onClick = create)
            SecondaryButton(stringResource(R.string.channels_join), Modifier.fillMaxWidth(), R.drawable.ic_login) { actions.open(ChannelDialog.Join(null)) }
            SecondaryButton(stringResource(R.string.devices_scan_qr), Modifier.fillMaxWidth(), R.drawable.ic_qr_scan, onClick = actions.scanQr)
        }
    }
}

@Composable
fun ChannelDialogs(
    dialog: ChannelDialog?, onDismiss: () -> Unit, onSave: (Channel) -> Unit, onLeave: (Channel) -> Unit, onShare: (Channel) -> Unit,
) {
    when (dialog) {
        null -> Unit
        ChannelDialog.Create -> CreateDialog(onDismiss, onSave)
        is ChannelDialog.Join -> JoinDialog(dialog.invite, onDismiss, onSave)
        is ChannelDialog.Invite -> InviteDialog(dialog.channel, onDismiss) { onShare(dialog.channel) }
        is ChannelDialog.Rename -> RenameDialog(dialog.channel, onDismiss, onSave)
        is ChannelDialog.Password -> PasswordDialog(dialog.channel, onDismiss, onSave)
        is ChannelDialog.Leave -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.channels_leave_title, dialog.channel.name)) },
            text = { Text(stringResource(R.string.channels_leave_body)) },
            confirmButton = {
                TextButton({ onLeave(dialog.channel); onDismiss() }) {
                    Text(stringResource(R.string.channels_leave), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun CreateDialog(onDismiss: () -> Unit, onSave: (Channel) -> Unit) {
    val fallback = stringResource(R.string.channels_default_name)
    var name by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf(RoomCode.generate().raw) }
    FormDialog(stringResource(R.string.channels_create), onDismiss, true, onConfirm = {
        onSave(Channel(RoomCode.parse(code)!!, name.trim().ifEmpty { fallback }, password))
    }) {
        NameField(name) { name = it }
        PasswordField(password, stringResource(R.string.channels_password_optional)) { password = it }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.channels_room_code), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(RoomCode.parse(code)!!.formatted, style = MaterialTheme.typography.titleMedium)
            }
            TextButton({ code = RoomCode.generate().raw }) { Text(stringResource(R.string.channels_new_code)) }
        }
    }
}

@Composable
private fun JoinDialog(invite: ChannelInvite?, onDismiss: () -> Unit, onSave: (Channel) -> Unit) {
    val fallback = stringResource(R.string.channels_default_name)
    var code by rememberSaveable { mutableStateOf(invite?.code?.formatted.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(invite?.name.orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    val parsed = RoomCode.parse(code)
    val complete = RoomCode.normalize(code).length >= RoomCode.LENGTH
    FormDialog(
        stringResource(R.string.channels_join), onDismiss, parsed != null && (invite?.needsPassword != true || password.isNotEmpty()),
        onConfirm = { onSave(Channel(parsed!!, name.trim().ifEmpty { fallback }, password)) },
    ) {
        if (invite == null) {
            OutlinedTextField(
                code, { code = it.uppercase().take(20) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.channels_room_code)) },
                isError = complete && parsed == null,
                supportingText = {
                    Text(stringResource(if (complete && parsed == null) R.string.channels_invalid_code else R.string.channels_code_help))
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            )
        } else Text(invite.code.formatted, style = MaterialTheme.typography.titleLarge)
        NameField(name) { name = it }
        PasswordField(password, stringResource(if (invite?.needsPassword == true) R.string.channels_password else R.string.channels_password_optional)) { password = it }
    }
}

@Composable
private fun RenameDialog(channel: Channel, onDismiss: () -> Unit, onSave: (Channel) -> Unit) {
    var name by rememberSaveable { mutableStateOf(channel.name) }
    FormDialog(stringResource(R.string.channels_rename), onDismiss, name.isNotBlank(), onConfirm = { onSave(channel.copy(name = name.trim())) }) {
        NameField(name) { name = it }
    }
}

@Composable
private fun PasswordDialog(channel: Channel, onDismiss: () -> Unit, onSave: (Channel) -> Unit) {
    var password by rememberSaveable { mutableStateOf(channel.password) }
    FormDialog(stringResource(R.string.channels_password_change), onDismiss, true, onConfirm = { onSave(channel.copy(password = password)) }) {
        PasswordField(password, stringResource(R.string.channels_password), stringResource(R.string.channels_password_change_help)) { password = it }
    }
}

@Composable
private fun InviteDialog(channel: Channel, onDismiss: () -> Unit, onShare: () -> Unit) {
    val bitmap = remember(channel) { qrBitmap(channel.invite.toUri()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(channel.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
                // Always dark on white with a quiet zone: inverted codes fail on many cameras.
                Image(
                    bitmap.asImageBitmap(), stringResource(R.string.a11y_qr, channel.name),
                    Modifier.widthIn(max = 260.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small).background(Color.White),
                    filterQuality = FilterQuality.None,
                )
                Text(channel.code.formatted, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.channels_invite_body), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                if (channel.password.isNotEmpty()) {
                    Text(stringResource(R.string.channels_invite_password_note), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                }
            }
        },
        confirmButton = { TextButton(onShare) { Text(stringResource(R.string.action_share)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun FormDialog(title: String, onDismiss: () -> Unit, valid: Boolean, onConfirm: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) { content() } },
        confirmButton = { TextButton({ onConfirm(); onDismiss() }, enabled = valid) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun NameField(value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, { onChange(it.take(ChannelInvite.MAX_NAME)) }, Modifier.fillMaxWidth(), singleLine = true,
    label = { Text(stringResource(R.string.channels_name)) }, placeholder = { Text(stringResource(R.string.channels_name_hint)) },
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
)

@Composable
private fun PasswordField(value: String, label: String, help: String = stringResource(R.string.channels_password_help), onChange: (String) -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value, { onChange(it.take(64)) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) }, supportingText = { Text(help) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton({ visible = !visible }) {
                Icon(
                    painterResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                    stringResource(if (visible) R.string.a11y_hide_password else R.string.a11y_show_password),
                )
            }
        },
    )
}

internal fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 3)
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val scale = 12
    val size = m.width * scale
    val pixels = IntArray(size * size) { i -> if (m[(i % size) / scale, (i / size) / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
