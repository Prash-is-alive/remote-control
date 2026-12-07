package org.prashisalive.smartremote.sheets

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import org.prashisalive.smartremote.support.HoldButton
import org.prashisalive.tvkit.RemoteButton
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.app.SleepTimerAlarm
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.media.CastPhase
import org.prashisalive.tvkit.media.DlnaTime

/**
 * Play an MP4 from this phone on the TV (BubbleUPnP style): pick a file, the phone serves it over Wi-Fi and the
 * TV's media player streams it. While it plays: a seek bar, ±10 s / ±30 s, play/pause and stop.
 */
@Composable
internal fun LocalPlaybackPage(model: RemoteModel) {
    val cast = model.cast
    val state = cast.state
    val file = cast.file
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) cast.pick(uri) }
    fun choose() = picker.launch(arrayOf("video/mp4"))
    val active = state.phase.isActive

    val started = state.phase != CastPhase.Idle

    SheetPage {
        if (started) {
            // One card for the file and its playback; "Choose another" is a quiet text link below it.
            NowPlaying(model)
        } else {
            SectionCard {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MenuIcon(Icons.Rounded.VideoFile)
                    Column(Modifier.weight(1f)) {
                        Text(
                            file?.name ?: if (cast.inspecting) "Reading the file…" else "No video picked",
                            color = Theme.text, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text(fileDetails(model) ?: "MP4 videos from this phone", color = Theme.muted, fontSize = 13.sp)
                    }
                }
            }
        }
        cast.pickError?.let { Hint(it, color = Theme.danger) }
        file?.compatibilityWarning?.let { warning ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Warning, null, tint = Theme.keyYellow, modifier = Modifier.size(18.dp))
                Hint("$warning You can still try.", color = Theme.keyYellow)
            }
        }
        if (started) {
            TextButton(onClick = { Haptics.tap(); choose() }, enabled = !cast.inspecting, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Choose another video", color = Theme.accent, fontSize = 15.sp)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PressButton(
                    if (file == null) "Choose a video" else "Choose another",
                    onClick = { Haptics.tap(); choose() },
                    icon = Icons.Rounded.VideoFile,
                    enabled = !cast.inspecting,
                    modifier = Modifier.weight(1f),
                    minHeight = 46.dp,
                )
                if (file != null) {
                    PressButton(
                        "Play on TV",
                        onClick = {
                            Haptics.tap()
                            // The "Playing on TV" notification (Pause/Stop) only shows with this permission.
                            if (!SleepTimerAlarm.canNotify(context)) model.requestNotifications()
                            cast.play()?.let(model::show)
                        },
                        icon = Icons.Rounded.PlayArrow,
                        background = Theme.power, pressed = Theme.powerPress, color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        minHeight = 46.dp,
                    )
                }
            }
        }

        Hint("Streams over Wi-Fi from this phone. Keep it on the TV's Wi-Fi; the screen can turn off.")
    }
}

private fun fileDetails(model: RemoteModel): String? = model.cast.file?.let { f ->
    listOfNotNull(sizeText(f.size), f.durationMillis?.let(DlnaTime::short), f.codecLine).joinToString(" · ")
}

/** The shared seek bar: a 4 dp rounded track, accent fill and a 14 dp round thumb. Commits on release. */
@Composable
internal fun CastSeekBar(
    fraction: Float,
    enabled: Boolean,
    onDrag: (Float) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumb = 14.dp
    val onDragNow by androidx.compose.runtime.rememberUpdatedState(onDrag)
    val onCommitNow by androidx.compose.runtime.rememberUpdatedState(onCommit)
    val f = fraction.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val inset = thumb.toPx() / 2
                fun frac(x: Float) = ((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onDragNow(frac(down.position.x))
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        onDragNow(frac(change.position.x))
                        change.consume()
                    }
                    onCommitNow()
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(thumb), contentAlignment = Alignment.CenterStart) {
            val travel = maxWidth - thumb
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Theme.surface))
            Box(Modifier.width(thumb / 2 + travel * f).height(4.dp).clip(CircleShape).background(Theme.accent))
            Box(
                Modifier.offset(x = travel * f).size(thumb).clip(CircleShape)
                    .background(if (enabled) Theme.accent else Theme.accent.copy(alpha = 0.4f)),
            )
        }
    }
}

@Composable
private fun NowPlaying(model: RemoteModel) {
    val cast = model.cast
    val state = cast.state
    val active = state.phase.isActive
    val duration = state.durationMillis ?: 0L

    // Ticks so the position moves smoothly between the TV's once-a-second answers.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.phase) {
        while (state.phase == CastPhase.Playing) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val position = if (dragging) (dragValue * duration).toLong() else cast.livePosition(now)

    SectionCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val (label, color) = castStatusLabel(state)
            Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Column {
                Text(
                    state.title ?: model.cast.file?.name.orEmpty(), color = Theme.text, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                fileDetails(model)?.let { Text(it, color = Theme.muted, fontSize = 13.sp) }
            }

            CastSeekBar(
                fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                enabled = active && duration > 0,
                onDrag = { dragging = true; dragValue = it },
                onCommit = {
                    if (dragging && duration > 0) {
                        Haptics.tap()
                        cast.seekTo((dragValue * duration).toLong())
                    }
                    dragging = false
                },
            )
            Row(Modifier.fillMaxWidth()) {
                Text(DlnaTime.short(position), color = Theme.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(
                    if (duration > 0) "-" + DlnaTime.short(duration - position) else "--:--",
                    color = Theme.muted, fontSize = 13.sp,
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CastKey(Icons.Rounded.Replay30, "Back 30 seconds", active) { cast.seekBy(-30_000) }
                CastKey(Icons.Rounded.Replay10, "Back 10 seconds", active) { cast.seekBy(-10_000) }
                if (active) {
                    val paused = state.phase == CastPhase.Paused
                    CastKey(
                        if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        if (paused) "Play" else "Pause",
                        enabled = state.phase == CastPhase.Playing || paused || state.phase == CastPhase.Buffering,
                        big = true,
                    ) { cast.togglePause() }
                } else {
                    CastKey(Icons.Rounded.Refresh, "Play again", enabled = model.cast.file != null, big = true) {
                        cast.play()?.let(model::show)
                    }
                }
                CastKey(Icons.Rounded.Forward10, "Forward 10 seconds", active) { cast.seekBy(10_000) }
                CastKey(Icons.Rounded.Forward30, "Forward 30 seconds", active) { cast.seekBy(30_000) }
            }
            VolumeRow(model, Modifier.fillMaxWidth(), alignment = Alignment.CenterHorizontally)
            if (active) {
                PressButton(
                    "Stop on TV",
                    onClick = { Haptics.tap(); cast.stop() },
                    icon = Icons.Rounded.Stop,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

internal fun castStatusLabel(state: org.prashisalive.tvkit.media.CastState): Pair<String, Color> = when (state.phase) {
    CastPhase.Connecting -> "Finding the TV…" to Theme.muted
    CastPhase.Loading -> "Loading on the TV…" to Theme.muted
    CastPhase.Buffering -> "Buffering…" to Theme.muted
    CastPhase.Playing -> "Playing on ${state.rendererName ?: "the TV"}" to Theme.accent
    CastPhase.Paused -> "Paused" to Theme.text
    CastPhase.Ended -> "Finished" to Theme.muted
    CastPhase.Stopped -> (state.message ?: "Stopped") to Theme.muted
    CastPhase.Failed -> (state.message ?: "Couldn't play") to Theme.danger
    CastPhase.Idle -> "" to Theme.muted
}

/** TV volume: - / level / + (hold to repeat) and a mute toggle. */
@Composable
internal fun VolumeRow(
    model: RemoteModel,
    modifier: Modifier = Modifier,
    keySize: Dp = 44.dp,
    alignment: Alignment.Horizontal = Alignment.Start,
) {
    val muted = model.status.muted == true
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp, alignment), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun step(icon: ImageVector, label: String, up: Boolean) = HoldButton(
            onPress = { model.volumeKey(up) },
            modifier = Modifier.size(keySize),
            background = Theme.surface,
            shape = CircleShape,
            contentDescription = label,
        ) {
            Box(Modifier.size(keySize), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Theme.text, modifier = Modifier.size(22.dp))
            }
        }
        step(Icons.Rounded.Remove, "TV volume down", false)
        Text(
            model.status.volume?.toString() ?: "--",
            color = Theme.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.widthIn(min = 28.dp), textAlign = TextAlign.Center,
        )
        step(Icons.Rounded.Add, "TV volume up", true)
        Box(
            Modifier
                .size(keySize)
                .pressable(
                    if (muted) Theme.mutedBackground else Theme.surface, Theme.surfacePress, CircleShape,
                    label = if (muted) "Unmute TV" else "Mute TV",
                    onClick = { model.press(RemoteButton.Mute) },
                )
                .semantics { contentDescription = if (muted) "Unmute TV" else "Mute TV" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, null,
                tint = if (muted) Theme.mutedForeground else Theme.text, modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
internal fun CastKey(icon: ImageVector, label: String, enabled: Boolean, big: Boolean = false, small: Boolean = false, onClick: () -> Unit) {
    val size = if (big) (if (small) 52.dp else 64.dp) else if (small) 40.dp else 48.dp
    Box(
        Modifier
            .size(size)
            .pressable(
                if (big) Theme.accent else Theme.surface,
                if (big) Theme.accent.copy(alpha = 0.8f) else Theme.surfacePress,
                CircleShape,
                enabled = enabled,
                label = label,
                onClick = { Haptics.tap(); onClick() },
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (big) Color(0xFF10132E) else Theme.text
        Icon(icon, null, tint = if (enabled) tint else tint.copy(alpha = 0.35f), modifier = Modifier.size(if (big) 30.dp else if (small) 22.dp else 24.dp))
    }
}

private fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}
