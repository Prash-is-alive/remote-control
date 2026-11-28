package org.prashisalive.smartremote.support

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

/**
 * Instant press feedback for ordinary buttons (port of `PressStyle`): colour on touch-down and a slight scale.
 * Use for anything that acts on a normal tap.
 */
fun Modifier.pressable(
    background: Color = Theme.surface,
    pressed: Color = Theme.surfacePress,
    shape: Shape = CircleShape,
    scale: Float = 0.96f,
    enabled: Boolean = true,
    label: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val isPressed by interaction.collectIsPressedAsState()
    val color by animateColorAsState(if (isPressed) pressed else background, Theme.pressSpring(), label = "press")
    val size by animateFloatAsState(if (isPressed) scale else 1f, Theme.pressSpring(), label = "scale")
    this
        .graphicsLayer {
            scaleX = size
            scaleY = size
        }
        .background(color, shape)
        .clickable(interaction, indication = null, enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
}

/**
 * A button that highlights on touch-down and sends on lift, so brushing it doesn't press it; sliding away more than
 * [Theme.CANCEL_DISTANCE_DP] cancels; holding still repeats when [repeats] (channel, ◀ ▶, volume ±).
 * Port of `HoldButton` in `Feedback.swift`.
 */
@Composable
fun HoldButton(
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    repeats: Boolean = true,
    background: Color = Color.Transparent,
    pressedBackground: Color = Theme.surfacePress,
    shape: Shape = androidx.compose.ui.graphics.RectangleShape,
    contentDescription: String? = null,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val action by rememberUpdatedState(onPress)
    val cancelPx = with(LocalDensity.current) { Theme.CANCEL_DISTANCE_DP * density }
    val color by animateColorAsState(if (pressed) pressedBackground else background, Theme.pressSpring(), label = "hold")
    var current by remember { mutableStateOf<HoldRepeat?>(null) }
    DisposableEffect(Unit) { onDispose { current?.end() } }
    Box(
        modifier
            .background(color, shape)
            .semantics {
                role = Role.Button
                contentDescription?.let { this[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] = listOf(it) }
                onClick { action(); true }
            }
            .pointerInput(repeats) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    val hold = HoldRepeat(if (repeats) ({ action() }) else null)
                    current = hold
                    var cancelled = false
                    var released = false
                    while (!released) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            released = true
                        } else if ((change.position - down.position).getDistance() > cancelPx) {
                            cancelled = true
                        }
                        if (cancelled) break
                    }
                    val tap = !hold.fired && !hold.ended
                    hold.end()
                    current = null
                    pressed = false
                    if (released && !cancelled && tap) action()
                }
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}
