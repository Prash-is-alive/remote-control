package org.prashisalive.smartremote.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.HoldRepeat
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.tvkit.RemoteButton
import kotlin.math.abs
import kotlin.math.hypot

/** A horizontal swipe on the arrow pad, handed to the pager (`PadPager.Swipe`). Values in px and px/s. */
sealed interface PadSwipe {
    data class Changed(val dx: Float) : PadSwipe
    data class Ended(val dx: Float, val velocity: Float) : PadSwipe
}

private enum class Zone(val button: RemoteButton) {
    Up(RemoteButton.Up), Down(RemoteButton.Down), Left(RemoteButton.Left), Right(RemoteButton.Right), Ok(RemoteButton.Enter)
}

/** OK key radius, as a fraction of the pad's width. */
private const val OK_RADIUS = 0.18f

/**
 * Smallest pad whose corner holds the page button clear of the circle: √2·(s/2 − 32) ≥ s/2 + 24 ⇔ s ≥ 334.
 */
private val CornerFitSide = 334.dp

/**
 * Round arrow pad: four sectors around a central OK key (port of `DPadView.swift` / `controls/dpad.js`).
 *
 * Keys highlight on touch-down and send on lift, so a touch that turns into a swipe presses nothing (OK would
 * otherwise open whatever is highlighted on the TV). Arrows repeat while held. A horizontal swipe goes to [onSwipe].
 */
@Composable
fun DPad(
    model: RemoteModel,
    showsPageButton: Boolean,
    modifier: Modifier = Modifier,
    onPageButton: () -> Unit = {},
    onSwipe: ((PadSwipe) -> Unit)? = null,
) {
    BoxWithConstraints(modifier) {
        // A circle in a square leaves the corners free: from 334 dp up, the 48 dp corner button (8 dp from the
        // edges) fits there without touching the circle, so only smaller pads give up a 60 dp strip.
        val full = minOf(maxWidth, maxHeight, 440.dp)
        val inset = if (showsPageButton && full < CornerFitSide) 60.dp else 0.dp
        val side = minOf(maxWidth - inset, maxHeight, 440.dp).coerceAtLeast(0.dp)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Pad(model, side, onSwipe)
        }
        if (showsPageButton) {
            CornerPageButton(
                Icons.Rounded.TouchApp,
                "Switch to touchpad",
                onPageButton,
                Modifier
                    .align(if (model.settings.leftHanded) Alignment.BottomEnd else Alignment.BottomStart)
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun Pad(model: RemoteModel, side: Dp, onSwipe: ((PadSwipe) -> Unit)?) {
    var pressed by remember { mutableStateOf<Zone?>(null) }
    val swipe by rememberUpdatedState(onSwipe)
    val arrowColors = Zone.entries.filter { it != Zone.Ok }.associateWith { zone ->
        animateColorAsState(if (pressed == zone) Color.White else Color(0xFF8A8A8D), tween(100), label = "arrow").value
    }
    val okColor by animateColorAsState(if (pressed == Zone.Ok) Color(0xFF2A2A2D) else Color(0xFF050505), tween(100), label = "ok")
    val okScale by animateFloatAsState(if (pressed == Zone.Ok) 0.92f else 1f, tween(100), label = "okScale")
    val okSide = side * 0.35f * 0.52f
    val okShape = RoundedCornerShape(okSide * 0.24f)

    Box(
        Modifier
            .size(side)
            .semantics {
                contentDescription = "Arrow keys and OK"
                onClick(label = "OK") { model.press(RemoteButton.Enter); true }
                customActions = listOf(
                    CustomAccessibilityAction("Up") { model.press(RemoteButton.Up); true },
                    CustomAccessibilityAction("Down") { model.press(RemoteButton.Down); true },
                    CustomAccessibilityAction("Left") { model.press(RemoteButton.Left); true },
                    CustomAccessibilityAction("Right") { model.press(RemoteButton.Right); true },
                )
            }
            .pointerInput(Unit) {
                val cancelPx = Theme.CANCEL_DISTANCE_DP * density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val sidePx = size.width.toFloat()
                    val x = down.position.x - sidePx / 2
                    val y = down.position.y - sidePx / 2
                    // Outside the circle: nothing to press, but a swipe still turns the page.
                    val inside = hypot(x, y) <= sidePx / 2
                    val zone = when {
                        !inside -> null
                        hypot(x, y) < sidePx * OK_RADIUS -> Zone.Ok
                        abs(x) > abs(y) -> if (x > 0) Zone.Right else Zone.Left
                        else -> if (y > 0) Zone.Down else Zone.Up
                    }
                    pressed = zone
                    var hold: HoldRepeat? = zone?.let { z ->
                        HoldRepeat(if (z == Zone.Ok) null else ({ model.press(z.button) }))
                    }
                    var swiping = false
                    var translation = Offset.Zero
                    val velocity = VelocityTracker()
                    velocity.addPosition(down.uptimeMillis, down.position)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            velocity.addPosition(change.uptimeMillis, change.position)
                            if (!change.pressed) break
                            translation = change.position - down.position
                            if (hold != null && translation.getDistance() > cancelPx) {
                                hold.end()
                                hold = null
                                pressed = null
                                if (swipe != null && abs(translation.x) > abs(translation.y)) swiping = true
                            } else if (zone == null && !swiping && translation.getDistance() > cancelPx &&
                                swipe != null && abs(translation.x) > abs(translation.y)
                            ) {
                                swiping = true
                            }
                            if (swiping) {
                                swipe?.invoke(PadSwipe.Changed(translation.x))
                                change.consume()
                            }
                        }
                        val h = hold
                        val z = pressed
                        if (h != null && z != null) {
                            val tap = !h.fired && !h.ended
                            h.end()
                            if (tap) model.press(z.button)
                        }
                        if (swiping) swipe?.invoke(PadSwipe.Ended(translation.x, velocity.calculateVelocity().x))
                    } catch (e: CancellationException) {
                        hold?.end()
                        if (swiping) swipe?.invoke(PadSwipe.Ended(translation.x, 0f))
                        throw e
                    } finally {
                        pressed = null
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = size.width
            val c = Offset(s / 2, s / 2)
            drawCircle(Color.Black, s / 2, c)
            val arrow = Size(22.dp.toPx(), 17.dp.toPx())
            val outline = TriangleShape.createOutline(arrow, LayoutDirection.Ltr, this)
            fun arrowAt(zone: Zone, degrees: Float) {
                rotate(degrees, c) {
                    translate(c.x - arrow.width / 2, c.y - s * 0.35f - arrow.height / 2) {
                        drawOutline(outline, arrowColors.getValue(zone))
                    }
                }
            }
            arrowAt(Zone.Up, 0f)
            arrowAt(Zone.Right, 90f)
            arrowAt(Zone.Down, 180f)
            arrowAt(Zone.Left, -90f)
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFF9A9A9D), Color(0xFF7D7D80)),
                    center = Offset(s / 2, s / 2 - s * 0.35f / 2 + s * 0.35f * 0.4f),
                    radius = s * 0.2f,
                ),
                radius = s * 0.35f / 2,
                center = c,
            )
        }
        Box(
            Modifier
                .size(okSide)
                .graphicsLayer {
                    scaleX = okScale
                    scaleY = okScale
                }
                .shadow(5.dp, okShape, ambientColor = Color.Black.copy(alpha = 0.45f), spotColor = Color.Black.copy(alpha = 0.45f))
                .background(okColor, okShape),
        )
    }
}
