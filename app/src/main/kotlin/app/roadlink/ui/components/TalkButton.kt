package app.roadlink.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.roadlink.R
import app.roadlink.data.TalkMode
import app.roadlink.ui.theme.RoadTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class TalkVisual { OFF, WAITING, IDLE, LISTENING, TRANSMITTING, RECEIVING, RECONNECTING }

/**
 * The talk button. The ring around it is drawn as painted lane markings and doubles as a level
 * meter: the dashes grow with the real microphone or speaker level and are still otherwise.
 */
@Composable
fun TalkButton(
    visual: TalkVisual,
    mode: TalkMode,
    title: String,
    hint: String,
    level: () -> Float,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val signals = RoadTheme.signals
    val scheme = MaterialTheme.colorScheme
    val live = visual == TalkVisual.TRANSMITTING
    val receiving = visual == TalkVisual.RECEIVING
    val enabled = visual == TalkVisual.IDLE || visual == TalkVisual.LISTENING || live || receiving

    val fill by animateColorAsState(
        when {
            live -> signals.talk
            receiving -> signals.receive
            enabled -> scheme.surfaceContainerHighest
            else -> scheme.surfaceContainer
        }, tween(120), label = "fill",
    )
    val content = when {
        live -> signals.onTalk
        receiving -> signals.onReceive
        enabled -> scheme.onSurface
        else -> scheme.onSurfaceVariant
    }
    val dash = when {
        live -> signals.talk
        receiving -> signals.receive
        enabled -> scheme.onSurfaceVariant
        else -> scheme.outlineVariant
    }
    val shownLevel by animateFloatAsState(if (live || receiving) level() else 0f, tween(80), label = "level")

    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val toggle by rememberUpdatedState(onToggle)

    val description = stringResource(R.string.a11y_ptt)
    val actionLabel = stringResource(if (live) R.string.a11y_ptt_stop else R.string.a11y_ptt_start)
    val usable = enabled && mode != TalkMode.VOICE

    BoxWithConstraints(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        val diameter = minOf(maxWidth, maxHeight)
        LaneRing(dash, { shownLevel }, Modifier.fillMaxSize())
        Column(
            Modifier
                .padding(diameter * 0.115f)
                .fillMaxSize()
                .clip(CircleShape)
                .background(fill)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    stateDescription = "$title. $hint"
                    role = Role.Button
                    liveRegion = LiveRegionMode.Polite
                    // Holding is impractical with TalkBack, so its double tap always toggles.
                    if (usable) onClick(actionLabel) { toggle(); true } else disabled()
                }
                .onKeyEvent { e ->
                    if (!usable || (e.key != Key.Enter && e.key != Key.DirectionCenter && e.key != Key.Spacebar)) return@onKeyEvent false
                    if (mode == TalkMode.TAP) { if (e.type == KeyEventType.KeyUp) toggle() }
                    else if (e.type == KeyEventType.KeyDown) press() else release()
                    true
                }
                .focusable(usable)
                .pointerInput(usable, mode) {
                    if (!usable) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        if (mode == TalkMode.TAP) toggle() else press()
                        try {
                            // The finger may drift off the button while riding. Only lifting it ends the hold.
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        } finally {
                            if (mode == TalkMode.HOLD) release()
                        }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painterResource(
                    when {
                        receiving -> R.drawable.ic_speaker
                        live || visual == TalkVisual.LISTENING -> R.drawable.ic_mic
                        enabled && mode != TalkMode.VOICE -> R.drawable.ic_mic
                        else -> R.drawable.ic_mic_off
                    },
                ),
                null, Modifier.size(diameter * 0.17f), tint = content,
            )
            // The circle cannot grow with the font size, so the words shrink to fit instead of being cut.
            val style = (if (diameter < 260.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium).copy(lineHeight = 1.15.em)
            Text(
                title, Modifier.padding(top = 8.dp).widthIn(max = diameter * 0.62f).heightIn(max = diameter * 0.24f), style = style,
                autoSize = TextAutoSize.StepBased(14.sp, style.fontSize, 1.sp),
                color = content, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Clip,
            )
            val small = MaterialTheme.typography.bodyMedium.copy(lineHeight = 1.25.em)
            Text(
                hint, Modifier.widthIn(max = diameter * 0.52f).heightIn(max = diameter * 0.18f), style = small,
                autoSize = TextAutoSize.StepBased(11.sp, small.fontSize, 1.sp),
                color = content, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
private fun LaneRing(color: Color, level: () -> Float, modifier: Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension / 2
        val inner = radius * 0.835f
        val room = radius - inner - radius * 0.02f
        val stroke = radius * 0.026f
        val value = level()
        for (i in 0 until DASHES) {
            val angle = 2 * PI * i / DASHES - PI / 2
            // Louder at the sides than at top and bottom, like sound leaving the button.
            val shape = 0.45f + 0.55f * abs(sin(angle * 2 + PI / 4)).toFloat()
            val length = room * (0.34f + 0.66f * value * shape)
            val direction = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            drawLine(color, center + direction * inner, center + direction * (inner + length), stroke, StrokeCap.Round)
        }
    }
}

private const val DASHES = 48
