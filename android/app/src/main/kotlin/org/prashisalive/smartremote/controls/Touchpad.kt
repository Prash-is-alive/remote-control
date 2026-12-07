package org.prashisalive.smartremote.controls

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.HoldButton
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.RemoteButton
import kotlin.math.hypot
import kotlin.math.min

private val CardShape = RoundedCornerShape(30.dp)

/**
 * Touchpad card (port of `TouchpadCard` in `Touchpad.swift`): the touch surface, the scroll strip and the ◀ ▶ pair
 * on one side (left by default, right when left-handed is off), and the corner button to switch to the arrow pad on
 * the other.
 */
@Composable
fun TouchpadCard(
    model: RemoteModel,
    showsPageButton: Boolean,
    modifier: Modifier = Modifier,
    onPageButton: () -> Unit = {},
) {
    val leftHanded = model.settings.leftHanded
    var used by remember { mutableStateOf(false) }
    val hintAlpha by animateFloatAsState(if (used) 0f else 1f, tween(300), label = "hint")

    BoxWithConstraints(
        modifier
            .clip(CardShape)
            .background(Theme.pad)
            .semantics { contentDescription = "Touchpad" },
    ) {
        TouchSurface(model, onFirstTouch = { used = true }, modifier = Modifier.fillMaxSize())
        if (maxHeight >= 280.dp) Text(
            "Drag to move · Tap to click\nTwo fingers to scroll\nTwo-finger tap = Back",
            fontSize = 13.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
            color = Color.White.copy(alpha = 0.28f),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 64.dp)
                .graphicsLayer { alpha = hintAlpha },
        )
        // Strip height: what's left after the ◀ ▶ pill, the gaps and the padding, at most 300 dp.
        val rawStrip = maxHeight - 24.dp - 44.dp - 16.dp * 2 - 8.dp
        val stripHeight = if (rawStrip < 48.dp) 0.dp else rawStrip.coerceIn(48.dp, 300.dp)
        Row(Modifier.fillMaxSize().padding(12.dp)) {
            if (leftHanded) {
                SideControls(model, leftHanded, stripHeight)
                Spacer(Modifier.weight(1f))
                if (showsPageButton) CornerPageButton(Icons.Rounded.Gamepad, "Switch to arrow pad", onPageButton)
            } else {
                if (showsPageButton) CornerPageButton(Icons.Rounded.Gamepad, "Switch to arrow pad", onPageButton)
                Spacer(Modifier.weight(1f))
                SideControls(model, leftHanded, stripHeight)
            }
        }
    }
}

@Composable
private fun SideControls(model: RemoteModel, leftHanded: Boolean, stripHeight: androidx.compose.ui.unit.Dp) {
    Column(
        Modifier.width(113.dp).fillMaxHeight(),
        horizontalAlignment = if (leftHanded) Alignment.Start else Alignment.End,
    ) {
        Spacer(Modifier.weight(1f).heightIn(min = 4.dp))
        if (stripHeight > 0.dp) ScrollStrip(
            onScroll = { dy -> model.addScroll(0f, dy * 1.5f) },
            modifier = Modifier.width(38.dp).height(stripHeight),
        )
        Spacer(Modifier.weight(1f).heightIn(min = 4.dp))
        Row(
            Modifier
                .width(113.dp)
                .height(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.07f)),
        ) {
            HoldButton(
                onPress = { model.press(RemoteButton.Left) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                pressedBackground = Color.White.copy(alpha = 0.14f),
                contentDescription = "Left",
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, null, Modifier.size(26.dp))
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.08f)))
            HoldButton(
                onPress = { model.press(RemoteButton.Right) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                pressedBackground = Color.White.copy(alpha = 0.14f),
                contentDescription = "Right",
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(26.dp))
            }
        }
    }
}

/** The round button in a pad's bottom corner that switches to the other pad. */
@Composable
fun CornerPageButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
        Box(
            Modifier
                .size(48.dp)
                .pressable(Color.Transparent, Color.White.copy(alpha = 0.08f), CircleShape, scale = 1f, onClick = onClick)
                .describe(label),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(24.dp))
        }
    }
}

/**
 * The scroll strip (port of `ScrollStrip`): drag the thumb; it springs back to the middle on release.
 * [onScroll] gets the finger movement in dp.
 */
@Composable
fun ScrollStrip(onScroll: (Float) -> Unit, modifier: Modifier = Modifier) {
    val scroll by rememberUpdatedState(onScroll)
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density

    BoxWithConstraints(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF7A7A7E))
            .semantics {
                contentDescription = "Scroll"
                customActions = listOf(
                    CustomAccessibilityAction("Scroll up") { scroll(-40f); true },
                    CustomAccessibilityAction("Scroll down") { scroll(40f); true },
                )
            }
            .pointerInput(Unit) {
                val limit = size.height * 0.3f
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    Haptics.grab()
                    var lastY = down.position.y
                    var current = offset.value
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dy = change.position.y - lastY
                        lastY = change.position.y
                        if (dy != 0f) {
                            current = (current + dy).coerceIn(-limit, limit)
                            scope.launch { offset.snapTo(current) }
                            scroll(dy / density)
                        }
                        change.consume()
                    }
                    scope.launch { offset.animateTo(0f, spring(dampingRatio = 1f, stiffness = stiffnessFor(0.25f))) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .padding(horizontal = 3.dp)
                .fillMaxWidth()
                .height(maxHeight * 0.4f)
                .graphicsLayer { translationY = offset.value }
                .clip(RoundedCornerShape(9.dp))
                .background(Color(0xFF050505)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF6B6B6F)))
        }
    }
}

/** One finger on the surface, drawn as a soft accent dot (the iOS `CALayer` dots). */
@Stable
private class TouchDot(start: Offset) {
    var position by mutableStateOf(start)
    val scale = Animatable(0.6f)
    val alpha = Animatable(1f)
}

/**
 * The multi-touch surface (port of `TouchSurfaceView`, itself a port of `controls/touchpad.js`). One finger moves the
 * pointer with acceleration, a tap clicks, two fingers scroll, a two-finger tap is Back. Movement is summed and sent
 * once per frame.
 */
@Composable
private fun TouchSurface(model: RemoteModel, onFirstTouch: () -> Unit, modifier: Modifier = Modifier) {
    val firstTouch by rememberUpdatedState(onFirstTouch)
    val scope = rememberCoroutineScope()
    val dots = remember { mutableStateListOf<TouchDot>() }
    val dotColor = Theme.accent.copy(alpha = 0.25f)
    // Pending movement, flushed once per frame: pointer in TV pixels, scroll in dp.
    val pending = remember { FloatArray(4) }
    var frameJob by remember { mutableStateOf<Job?>(null) }

    fun flush() {
        if (pending[0] != 0f || pending[1] != 0f) model.addMove(pending[0], pending[1])
        if (pending[2] != 0f || pending[3] != 0f) model.addScroll(pending[2], pending[3])
        pending.fill(0f)
    }

    fun schedule() {
        if (frameJob?.isActive == true) return
        frameJob = scope.launch {
            withFrameNanos { }
            flush()
        }
    }

    Box(
        modifier
            .semantics {
                contentDescription = "Touchpad surface"
                onClick(label = "Click on the TV") { model.touchpadTap(); true }
            }
            .drawBehind {
                val radius = 23.dp.toPx()
                for (dot in dots) {
                    drawCircle(dotColor.copy(alpha = dotColor.alpha * dot.alpha.value), radius * dot.scale.value, dot.position)
                }
            }
            .pointerInput(Unit) {
                val tapMaxMove = 8.dp.toPx()
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    firstTouch()
                    val start = SystemClock.uptimeMillis()
                    val positions = HashMap<PointerId, Offset>()
                    val origins = HashMap<PointerId, Offset>()
                    val fingerDots = HashMap<PointerId, TouchDot>()
                    var moved = false
                    var maxFingers = 0
                    var cancelled = false

                    fun addFinger(id: PointerId, at: Offset) {
                        positions[id] = at
                        origins[id] = at
                        val dot = TouchDot(at)
                        fingerDots[id] = dot
                        dots += dot
                        scope.launch { dot.scale.animateTo(1f, tween(200)) }
                        maxFingers = maxOf(maxFingers, positions.size)
                    }

                    fun removeFinger(id: PointerId) {
                        positions.remove(id)
                        val dot = fingerDots.remove(id) ?: return
                        scope.launch {
                            launch { dot.scale.animateTo(1.25f, tween(200)) }
                            dot.alpha.animateTo(0f, tween(200))
                            dots.remove(dot)
                        }
                    }

                    addFinger(first.id, first.position)
                    first.consume()
                    try {
                        while (positions.isNotEmpty()) {
                            val event = awaitPointerEvent()
                            var sumX = 0f
                            var sumY = 0f
                            for (change in event.changes) {
                                val id = change.id
                                val last = positions[id]
                                when {
                                    last == null && change.pressed -> addFinger(id, change.position)
                                    last != null && change.pressed -> {
                                        sumX += change.position.x - last.x
                                        sumY += change.position.y - last.y
                                        positions[id] = change.position
                                        fingerDots[id]?.position = change.position
                                        val origin = origins[id] ?: change.position
                                        if (!moved && (change.position - origin).getDistance() > tapMaxMove) moved = true
                                    }
                                    last != null -> removeFinger(id)
                                }
                                change.consume()
                            }
                            if (sumX != 0f || sumY != 0f) {
                                val fingers = positions.size.coerceAtLeast(1)
                                val dx = sumX / density
                                val dy = sumY / density
                                if (fingers >= 2) {
                                    pending[2] += dx / fingers
                                    pending[3] += dy / fingers
                                } else {
                                    val accel = 1 + min(hypot(dx, dy) / 14f, 2f) // quick flicks travel further
                                    val speed = model.settings.pointerSpeed
                                    pending[0] += dx * speed * accel
                                    pending[1] += dy * speed * accel
                                }
                                schedule()
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        cancelled = true
                        positions.keys.toList().forEach(::removeFinger)
                        throw e
                    }
                    if (!cancelled && !moved && SystemClock.uptimeMillis() - start < TAP_MAX_DURATION_MILLIS) {
                        if (maxFingers >= 2) model.press(RemoteButton.Back) else model.touchpadTap()
                    }
                }
            },
    )
}

private const val TAP_MAX_DURATION_MILLIS = 280L
