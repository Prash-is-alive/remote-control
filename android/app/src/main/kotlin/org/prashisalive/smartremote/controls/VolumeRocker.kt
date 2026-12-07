package org.prashisalive.smartremote.controls

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.HoldRepeat
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.tvkit.RemoteButton
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SEND_EVERY_MILLIS = 60L
private const val SETTLE_AFTER_MILLIS = 700L
private val DragThreshold = 8.dp
private val RockerShape = RoundedCornerShape(30.dp)

/**
 * Volume rocker that doubles as a slider (port of `VolumeRocker.swift` / `controls/volume.js`).
 *   tap + / −        one step on release; hold to repeat
 *   press and drag   slide the volume: the fill follows the finger 1:1 relative to where it started (touching the
 *                    middle never jumps to 50) and rubber-bands past 0 and 100.
 * While sliding, the newest level goes out at most every 60 ms, plus once on release, and live status is ignored
 * until 0.7 s after release so the number doesn't fight the finger. A haptic tick every 10 steps.
 */
@Composable
fun VolumeRocker(model: RemoteModel, modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val scope = rememberCoroutineScope()
    var level by remember { mutableFloatStateOf(model.status.volume?.toFloat() ?: 0f) }
    var scrubbing by remember { mutableStateOf(false) }
    var settleUntil by remember { mutableLongStateOf(0L) }
    var pressedStep by remember { mutableIntStateOf(0) }
    val sender = remember { VolumeSender(model) }

    val volume = model.status.volume
    LaunchedEffect(volume) {
        if (volume != null && !scrubbing && SystemClock.uptimeMillis() >= settleUntil) level = volume.toFloat()
    }

    val muted = model.status.muted == true
    val fraction = level.coerceIn(0f, 100f) / 100f
    val shownFraction by animateFloatAsState(
        fraction,
        if (scrubbing) snap() else Theme.moveSpring(),
        label = "volumeFill",
    )
    val scale by animateFloatAsState(if (scrubbing && !reduceMotion) 1.03f else 1f, Theme.pressSpring(), label = "scrub")
    // Subtle at rest (surface nudged 30% toward the pressed shade), clearer while dragging.
    val restFill = androidx.compose.ui.graphics.lerp(Theme.surface, Theme.surfacePress, 0.3f)
    val dragFill = androidx.compose.ui.graphics.lerp(Theme.surface, Theme.surfacePress, 0.85f)
    val fillColor by animateColorAsState(
        when {
            scrubbing -> dragFill
            muted -> androidx.compose.ui.graphics.lerp(Theme.surface, Color(0xFFFF6B61), 0.08f)
            else -> restFill
        },
        label = "volumeFillColor",
    )

    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RockerShape)
            .background(Theme.surface)
            .semantics {
                contentDescription = "Volume"
                stateDescription = if (muted) "Muted" else "${level.roundToInt()}"
                customActions = listOf(
                    CustomAccessibilityAction("Volume up") { model.press(RemoteButton.VolumeUp); true },
                    CustomAccessibilityAction("Volume down") { model.press(RemoteButton.VolumeDown); true },
                )
            }
            .pointerInput(Unit) {
                val threshold = DragThreshold.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val height = size.height.toFloat()
                    if (model.tvIsOff) {
                        model.show(RemoteModel.TV_OFF_MESSAGE)
                        // Swallow the rest of this touch.
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    val step = when {
                        down.position.y < height / 3 -> 1
                        down.position.y > height * 2 / 3 -> -1
                        else -> 0
                    }
                    pressedStep = step
                    val stepButton = if (step > 0) RemoteButton.VolumeUp else RemoteButton.VolumeDown
                    var hold: HoldRepeat? = if (step == 0) null else HoldRepeat({ model.press(stepButton) })
                    val startLevel = level
                    var lastTick = (level / 10).roundToInt()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            if (hold?.fired == true) continue // a held step repeats; it doesn't turn into a slide
                            val dy = change.position.y - down.position.y
                            if (!scrubbing) {
                                if (abs(dy) < threshold) continue
                                scrubbing = true
                                hold?.end() // a slide, not a press: no step and no repeat
                                hold = null
                                pressedStep = 0
                                Haptics.grab()
                            }
                            change.consume()
                            // The full height is the full 0-100 range, so the fill edge stays under the finger.
                            level = resist(startLevel - dy / height * 100)
                            val target = level.coerceIn(0f, 100f).roundToInt()
                            val tick = (target / 10f).roundToInt()
                            if (tick != lastTick) {
                                lastTick = tick
                                Haptics.tick()
                            }
                            sender.send(scope, target)
                        }
                    } catch (e: CancellationException) {
                        hold?.end()
                        scrubbing = false
                        pressedStep = 0
                        throw e
                    }
                    pressedStep = 0
                    val h = hold
                    if (scrubbing) {
                        scrubbing = false
                        level = level.coerceIn(0f, 100f).roundToInt().toFloat()
                        sender.send(scope, level.roundToInt(), final = true)
                        settleUntil = SystemClock.uptimeMillis() + SETTLE_AFTER_MILLIS
                    } else if (h != null && step != 0 && !h.fired && !h.ended) {
                        h.end()
                        model.press(stepButton)
                    } else {
                        h?.end()
                    }
                }
            },
    ) {
        // The fill shows the level.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(shownFraction)
                .background(fillColor),
        )
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            StepArea(Icons.Rounded.Add, pressedStep == 1, Modifier.weight(1f))
            VolumeLabel(model, scrubbing, level)
            StepArea(Icons.Rounded.Remove, pressedStep == -1, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StepArea(icon: androidx.compose.ui.graphics.vector.ImageVector, pressed: Boolean, modifier: Modifier) {
    val color by animateColorAsState(if (pressed) Theme.surfacePress else Color.Transparent, Theme.pressSpring(), label = "step")
    Box(modifier.fillMaxWidth().background(color), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(30.dp))
    }
}

/** Digits of equal width, so the level doesn't jitter while sliding. */
private val TabularNumbers = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum")

@Composable
private fun VolumeLabel(model: RemoteModel, scrubbing: Boolean, level: Float) {
    val muted = model.status.muted == true
    Column(Modifier.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("VOL", fontSize = 17.sp, letterSpacing = 0.5.sp)
        when {
            scrubbing -> Text(
                "${level.roundToInt()}",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = Theme.text,
                style = TabularNumbers,
            )
            model.isLive -> Text(
                if (muted) "Muted" else model.status.volume?.toString().orEmpty(),
                fontSize = 12.sp,
                color = if (muted) Theme.danger else Color(0xFFC4C4C8),
                style = TabularNumbers,
            )
            else -> Text(" ", fontSize = 12.sp)
        }
    }
}

/** Rubber-band resistance for values dragged past 0 or 100. */
private fun resist(value: Float): Float = when {
    value > 100 -> 100 + rubberband(value - 100, dimension = 10f)
    value < 0 -> rubberband(value, dimension = 10f)
    else -> value
}

/** Sends the newest level at most every 60 ms, plus once on release. */
private class VolumeSender(private val model: RemoteModel) {
    private var lastSent = -1
    private var lastSentAt = 0L
    private var pending: Job? = null

    fun send(scope: kotlinx.coroutines.CoroutineScope, target: Int, final: Boolean = false) {
        pending?.cancel()
        val wait = SEND_EVERY_MILLIS - (SystemClock.uptimeMillis() - lastSentAt)
        if (final || wait <= 0) {
            flush(target)
        } else {
            pending = scope.launch {
                delay(wait)
                flush(target)
            }
        }
    }

    private fun flush(target: Int) {
        if (target == lastSent) return
        lastSent = target
        lastSentAt = SystemClock.uptimeMillis()
        model.setVolume(target)
    }
}
