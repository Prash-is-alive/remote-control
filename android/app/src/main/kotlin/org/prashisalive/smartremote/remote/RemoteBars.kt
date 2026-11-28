package org.prashisalive.smartremote.remote

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SettingsInputHdmi
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TvOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.prashisalive.smartremote.app.Banner
import org.prashisalive.smartremote.app.MenuDestination
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.app.SheetRoute
import org.prashisalive.smartremote.controls.LocalCompactControls
import org.prashisalive.smartremote.controls.VolumeRocker
import org.prashisalive.smartremote.controls.describe
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.HoldButton
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.RemoteButton
import org.prashisalive.tvkit.SleepTimer
import org.prashisalive.tvkit.TVPower

/** Ports `RemoteBars.swift`: the bars and clusters the remote's layouts are built from. */

/** Power · Inputs · ☰ */
@Composable
fun TopBar(model: RemoteModel, modifier: Modifier = Modifier) {
    val compact = LocalCompactControls.current
    val size = if (compact) 46.dp else 52.dp
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(size)
                .pressable(Theme.power, Theme.powerPress, CircleShape, scale = 0.94f) { model.togglePower() }
                .describe("Power"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(26.dp), tint = Color.White)
        }

        Spacer(Modifier.weight(1f))

        Row(
            Modifier
                .height(size)
                .pressable(Theme.pill, Theme.pillPress) {
                    Haptics.tap()
                    model.sheet = SheetRoute.Inputs
                }
                .describe("Choose input")
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.SettingsInputHdmi, null, Modifier.size(22.dp))
            Text("Inputs", fontSize = if (compact) 17.sp else 19.sp, fontWeight = FontWeight.Medium)
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(18.dp))
        }

        Spacer(Modifier.weight(1f))

        Box(
            Modifier
                .size(size)
                .pressable(Theme.pill, Theme.pillPress, CircleShape, scale = 0.94f) {
                    Haptics.tap()
                    model.openMenu()
                }
                .describe("Menu"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Menu, null, Modifier.size(24.dp))
        }
    }
}

/** What fills the status line right now. Its key decides when the line cross-fades. */
private sealed interface StatusContent {
    val key: Any

    data class Toast(val text: String, val id: Long) : StatusContent {
        override val key: Any get() = "toast-$id"
    }

    data class Message(val banner: Banner) : StatusContent {
        override val key: Any get() = banner
    }

    data object Now : StatusContent {
        override val key: Any get() = "now"
    }
}

/**
 * What's on screen, or the connection banner when something is wrong (never both); toasts take the line for a
 * moment, so they never cover a control. One line replaces another without the two ever overlapping: the old one
 * fades out quickly, the new one fades in just after.
 */
@Composable
fun StatusLine(model: RemoteModel, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            now = SystemClock.elapsedRealtime()
        }
    }
    val toast = model.toast
    val banner = model.banner(now)
    val content: StatusContent = when {
        toast != null -> StatusContent.Toast(toast.text, toast.id)
        banner != null -> StatusContent.Message(banner)
        else -> StatusContent.Now
    }

    val view = LocalView.current
    LaunchedEffect(toast?.id) {
        if (toast != null && model.sheet == null) view.announceForAccessibility(toast.text)
    }

    AnimatedContent(
        targetState = content,
        modifier = modifier.fillMaxWidth().heightIn(min = 30.dp),
        contentKey = { it.key },
        transitionSpec = {
            fadeIn(tween(180, delayMillis = 100, easing = EaseOut)) togetherWith fadeOut(tween(100, easing = EaseIn))
        },
        contentAlignment = Alignment.Center,
        label = "status",
    ) { shown ->
        when (shown) {
            is StatusContent.Toast -> Text(
                shown.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = Theme.text,
                maxLines = 2,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 30.dp)
                    .background(Theme.cardPress, RoundedCornerShape(12.dp))
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
            is StatusContent.Message -> BannerView(shown.banner, model::retry)
            StatusContent.Now -> NowBar(model)
        }
    }
}

@Composable
fun BannerView(banner: Banner, action: () -> Unit) {
    val text = when (banner) {
        Banner.Connecting -> "Connecting…"
        is Banner.Failed -> banner.text
        is Banner.Action -> banner.text
        is Banner.Problem -> banner.text
    }
    val color = when (banner) {
        Banner.Connecting -> Theme.muted
        is Banner.Failed, is Banner.Problem -> Theme.danger
        is Banner.Action -> Theme.accent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 30.dp)
            .pressable(Theme.card, Theme.cardPress, RoundedCornerShape(12.dp), scale = 1f, enabled = banner != Banner.Connecting) {
                Haptics.tap()
                action()
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (banner == Banner.Connecting) {
            CircularProgressIndicator(Modifier.size(14.dp), color = Theme.text, strokeWidth = 2.dp)
        }
        Text(text, fontSize = 13.sp, color = color, textAlign = TextAlign.Center)
    }
}

/** Green dot + app on screen, and the screen-off / sleep-timer chips. */
@Composable
private fun NowBar(model: RemoteModel) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val live = model.isLive
        Row(
            Modifier
                .weight(1f)
                .clearAndSetSemantics { contentDescription = "On screen: ${model.nowPlaying}" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).background(if (live) Theme.ok else Theme.faint, CircleShape))
            Text(
                model.nowPlaying,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (live) Theme.text else Theme.muted,
            )
        }
        if (model.status.power == TVPower.ScreenOff) {
            Chip("Screen off · tap to wake", Icons.Rounded.TvOff) { model.setScreen(on = true) }
        }
        val timer = model.sleepTimer
        if (timer != null) {
            // The label shows whole minutes, so a refresh every 15 s is plenty.
            var wallNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(timer) {
                while (true) {
                    wallNow = System.currentTimeMillis()
                    delay(15_000)
                }
            }
            Chip(SleepTimer.format(timer.remainingMillis(wallNow)), Icons.Rounded.Bedtime) {
                model.openMenu(MenuDestination.Sleep)
            }
        }
    }
}

@Composable
private fun Chip(text: String, icon: ImageVector, action: () -> Unit) {
    Row(
        Modifier
            .height(30.dp)
            .pressable(Theme.card, Theme.cardPress) {
                Haptics.tap()
                action()
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(15.dp))
        Text(text, fontSize = 13.sp, maxLines = 1)
    }
}

/** VOL rocker/slider · 123 and MUTE · CH rocker. */
@Composable
fun ControlCluster(model: RemoteModel, modifier: Modifier = Modifier) {
    val spacing = if (LocalCompactControls.current) 10.dp else 12.dp
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
        VolumeRocker(model, Modifier.weight(1f).fillMaxHeight())
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            NumpadButton(model, Modifier.weight(1f).fillMaxWidth())
            MuteButton(model, Modifier.weight(1f).fillMaxWidth())
        }
        Rocker(
            "CH",
            Modifier.weight(1f).fillMaxHeight(),
            top = {
                HoldButton(
                    onPress = { model.press(RemoteButton.ChannelUp) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentDescription = "Channel up",
                ) { Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.size(32.dp)) }
            },
            bottom = {
                HoldButton(
                    onPress = { model.press(RemoteButton.ChannelDown) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentDescription = "Channel down",
                ) { Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(32.dp)) }
            },
        )
    }
}

private val ClusterShape = RoundedCornerShape(30.dp)

@Composable
private fun NumpadButton(model: RemoteModel, modifier: Modifier) {
    Column(
        modifier
            .pressable(Theme.surface, Theme.surfacePress, ClusterShape) {
                Haptics.tap()
                model.sheet = SheetRoute.Numpad
            }
            .describe("Number pad and colour keys"),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("123", fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (color in listOf(Theme.keyRed, Theme.keyGreen, Theme.keyYellow, Theme.keyBlue)) {
                Box(Modifier.size(6.dp).background(color, CircleShape))
            }
        }
    }
}

@Composable
private fun MuteButton(model: RemoteModel, modifier: Modifier) {
    val muted = model.status.muted == true && model.isLive
    val foreground = if (muted) Theme.mutedForeground else Theme.text
    Column(
        modifier
            .pressable(
                if (muted) Theme.mutedBackground else Theme.surface,
                if (muted) Color(0xFF6B3232) else Theme.surfacePress,
                ClusterShape,
                scale = 0.97f,
            ) { model.press(RemoteButton.Mute) }
            .describe(if (muted) "Unmute" else "Mute"),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            null,
            Modifier.size(24.dp),
            tint = foreground,
        )
        Text(
            if (muted) "MUTED" else "MUTE",
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.3.sp,
            color = foreground,
        )
    }
}

/** A tall pill with a button at each end and a label in the middle. */
@Composable
fun Rocker(
    label: String,
    modifier: Modifier = Modifier,
    top: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
    bottom: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier.clip(ClusterShape).background(Theme.surface),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        top()
        Text(label, fontSize = 17.sp, letterSpacing = 0.5.sp, modifier = Modifier.padding(vertical = 4.dp))
        bottom()
    }
}

/** Back · Apps · Home */
@Composable
fun BottomBar(model: RemoteModel, modifier: Modifier = Modifier) {
    val height = if (LocalCompactControls.current) 52.dp else 64.dp
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BarButton(Icons.AutoMirrored.Rounded.Undo, "Back", height) { model.press(RemoteButton.Back) }
        BarButton(Icons.Rounded.GridView, "Apps", height) {
            Haptics.tap()
            model.sheet = SheetRoute.Apps
        }
        BarButton(Icons.Outlined.Home, "Home", height) { model.press(RemoteButton.Home) }
    }
}

@Composable
private fun RowScope.BarButton(icon: ImageVector, label: String, height: androidx.compose.ui.unit.Dp, action: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .height(height)
            .pressable(Theme.pill, Theme.pillPress, scale = 0.97f, onClick = action)
            .describe(label),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(27.dp))
    }
}

/** ⏪ ▶ ⏸ ⏩ ⏹ */
@Composable
fun MediaRow(model: RemoteModel, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MediaKey(Icons.Rounded.FastRewind, "Rewind") { model.press(RemoteButton.Rewind) }
        MediaKey(Icons.Rounded.PlayArrow, "Play") { model.press(RemoteButton.Play) }
        MediaKey(Icons.Rounded.Pause, "Pause") { model.press(RemoteButton.Pause) }
        MediaKey(Icons.Rounded.FastForward, "Fast forward") { model.press(RemoteButton.FastForward) }
        MediaKey(Icons.Rounded.Stop, "Stop") { model.press(RemoteButton.Stop) }
    }
}

@Composable
private fun RowScope.MediaKey(icon: ImageVector, label: String, action: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 52.dp)
            .pressable(Theme.surface, Theme.surfacePress, RoundedCornerShape(16.dp), onClick = action)
            .describe(label),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp))
    }
}

/** The rounded-square icon used in the quick-panel tiles. */
@Composable
internal fun TileIcon(icon: ImageVector, tint: Color = Theme.text) {
    Box(
        Modifier.size(34.dp).background(Theme.surface, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = tint)
    }
}
