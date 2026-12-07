package org.prashisalive.smartremote.remote

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Stop
import org.prashisalive.smartremote.sheets.CastSeekBar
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.prashisalive.smartremote.app.MenuDestination
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.sheets.CastKey
import org.prashisalive.smartremote.sheets.VolumeRow
import org.prashisalive.smartremote.sheets.castStatusLabel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.media.CastPhase
import org.prashisalive.tvkit.media.DlnaTime

/** Compact now-playing controls for a video streamed from this phone; shown on the main remote only while it plays. */
@Composable
fun NowPlayingBar(model: RemoteModel, modifier: Modifier = Modifier) {
    val visible = model.cast.state.phase.isActive
    AnimatedVisibility(
        visible,
        modifier = modifier,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        BoxWithConstraints {
            if (maxWidth >= 600.dp) NowPlayingCard(model) else MiniPlayer(model)
        }
    }
}

/** Apple-Music-style mini-player for phones: title and status, a progress line, and just -10 / play / +10. */
@Composable
private fun MiniPlayer(model: RemoteModel) {
    val cast = model.cast
    val state = cast.state
    val duration = state.durationMillis ?: 0L
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.phase) {
        while (state.phase == CastPhase.Playing) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val position = cast.livePosition(now)
    val paused = state.phase == CastPhase.Paused
    val canToggle = state.phase == CastPhase.Playing || paused || state.phase == CastPhase.Buffering
    val (label, labelColor) = castStatusLabel(state)
    val times = if (duration > 0) " · ${DlnaTime.short(position)} / ${DlnaTime.short(duration)}" else ""
    val shape = RoundedCornerShape(18.dp)

    Box(Modifier.fillMaxWidth().clip(shape).background(Theme.card)) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 10.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressable(Theme.card, Theme.cardPress, RoundedCornerShape(14.dp), scale = 0.99f, label = "Open video controls") {
                        Haptics.tap()
                        model.openMenu(MenuDestination.LocalVideo)
                    }
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    state.title.orEmpty(), color = Theme.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(label + times, color = labelColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CastKey(Icons.Rounded.Replay10, "Back 10 seconds", true, small = true) { cast.seekBy(-10_000) }
            CastKey(
                if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Play" else "Pause",
                canToggle, big = true, small = true,
            ) { cast.togglePause() }
            CastKey(Icons.Rounded.Forward10, "Forward 10 seconds", true, small = true) { cast.seekBy(10_000) }
        }
        val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Theme.surface)) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Theme.accent))
        }
    }
}

@Composable
private fun NowPlayingCard(model: RemoteModel) {
    val cast = model.cast
    val state = cast.state
    val duration = state.durationMillis ?: 0L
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
    val paused = state.phase == CastPhase.Paused
    val canToggle = state.phase == CastPhase.Playing || paused || state.phase == CastPhase.Buffering
    val (label, labelColor) = castStatusLabel(state)

    Column(
        Modifier.fillMaxWidth().background(Theme.card, RoundedCornerShape(18.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pressable(Theme.card, Theme.cardPress, RoundedCornerShape(10.dp), scale = 0.99f, label = "Open video controls") {
                    Haptics.tap()
                    model.openMenu(MenuDestination.LocalVideo)
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                state.title.orEmpty(), color = Theme.text, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text(label, color = labelColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        CastSeekBar(
            fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
            enabled = duration > 0,
            onDrag = { dragging = true; dragValue = it },
            onCommit = {
                if (dragging && duration > 0) {
                    Haptics.tap()
                    cast.seekTo((dragValue * duration).toLong())
                }
                dragging = false
            },
            modifier = Modifier.height(24.dp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(DlnaTime.short(position), color = Theme.muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(if (duration > 0) "-" + DlnaTime.short((duration - position).coerceAtLeast(0)) else "--:--", color = Theme.muted, fontSize = 11.sp)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CastKey(Icons.Rounded.Replay10, "Back 10 seconds", true, small = true) { cast.seekBy(-10_000) }
                CastKey(
                    if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Play" else "Pause",
                    canToggle, big = true, small = true,
                ) { cast.togglePause() }
                CastKey(Icons.Rounded.Forward10, "Forward 10 seconds", true, small = true) { cast.seekBy(10_000) }
                CastKey(Icons.Rounded.Stop, "Stop on TV", true, small = true) { cast.stop() }
            }
            VolumeRow(model, keySize = 40.dp)
        }
    }
}
