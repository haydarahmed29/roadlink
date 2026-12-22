package app.roadlink.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.roadlink.R
import app.roadlink.core.session.Problem
import app.roadlink.radio.RadioController
import app.roadlink.ui.text
import app.roadlink.ui.theme.Space

/** Page frame: a large title, then content that stays readable on wide screens. */
@Composable
fun Page(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Space.l).padding(top = Space.m, bottom = Space.xxl),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = Space.touch), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onBack, Modifier.padding(end = Space.xs)) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.action_back))
                    }
                }
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                action?.invoke()
            }
            content()
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = Space.xl, bottom = Space.s).heightIn(min = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        action?.invoke()
    }
}

/** Groups rows that belong together. */
@Composable
fun Panel(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(0.dp), content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
fun RowText(title: String, detail: String?, modifier: Modifier = Modifier, detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Column(modifier.padding(vertical = Space.m)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor)
    }
}

@Composable
fun ActionRow(
    title: String, detail: String? = null, @DrawableRes icon: Int? = null, onClick: (() -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        RowText(title, detail, Modifier.weight(1f))
        when {
            trailing != null -> trailing()
            onClick != null -> Icon(painterResource(R.drawable.ic_chevron), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SwitchRow(title: String, detail: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 64.dp).padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        RowText(title, detail, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun SliderRow(title: String, detail: String? = null, value: Int, range: IntRange, step: Int, format: @Composable (Int) -> String, onChange: (Int) -> Unit) {
    var dragging by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val shown = (Math.round(dragging / step) * step).coerceIn(range)
    val label = format(shown)
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowText(title, detail, Modifier.weight(1f))
            Text(label, Modifier.padding(start = Space.m), style = MaterialTheme.typography.titleMedium)
        }
        Slider(
            dragging, { dragging = it }, Modifier.semantics { contentDescription = title; stateDescription = label },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            onValueChangeFinished = { onChange(shown) },
        )
    }
}

class Choice<T>(val value: T, val label: String, val detail: String? = null)

@Composable
fun <T> ChoiceDialog(title: String, choices: List<Choice<T>>, selected: T, onDismiss: () -> Unit, onSelect: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().selectable(c.value == selected, role = Role.RadioButton) { onSelect(c.value); onDismiss() }
                            .heightIn(min = Space.touch),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        RadioButton(c.value == selected, onClick = null)
                        RowText(c.label, c.detail, Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = Space.touch), enabled = enabled, shape = MaterialTheme.shapes.medium) { ButtonContent(text, icon) }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier.heightIn(min = Space.touch), enabled = enabled, shape = MaterialTheme.shapes.medium) { ButtonContent(text, icon) }
}

@Composable
private fun ButtonContent(text: String, @DrawableRes icon: Int?) {
    if (icon != null) Icon(painterResource(icon), null, Modifier.padding(end = Space.s).size(22.dp))
    Text(text, style = MaterialTheme.typography.labelLarge)
}

/** Marks a real connection state. Shape differs as well as colour. */
@Composable
fun StateDot(color: Color, filled: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(12.dp).background(color, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
        if (!filled) Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.background, androidx.compose.foundation.shape.CircleShape))
    }
}

@Composable
fun ProblemCard(problem: Problem, onAction: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val t = problem.text
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(start = Space.l, top = Space.m, end = Space.xs, bottom = Space.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_warning), null, Modifier.padding(end = Space.m), tint = MaterialTheme.colorScheme.error)
                Text(stringResource(t.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                IconButton(onDismiss) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_close), tint = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            Text(
                if (problem == Problem.ROOM_FULL) stringResource(t.body, RadioController.MAX_MEMBERS) else stringResource(t.body),
                Modifier.padding(end = Space.l), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onAction, Modifier.align(Alignment.End)) { Text(stringResource(t.actionLabel), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = Space.l, vertical = Space.l), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ValueRow(label: String, value: String?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.l, vertical = Space.s).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value ?: stringResource(R.string.not_measured), Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
}
