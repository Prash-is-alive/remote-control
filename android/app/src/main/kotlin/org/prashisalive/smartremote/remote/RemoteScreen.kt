package org.prashisalive.smartremote.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.prashisalive.smartremote.app.MenuDestination
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.controls.DPad
import org.prashisalive.smartremote.controls.LocalCompactControls
import org.prashisalive.smartremote.controls.PadPager
import org.prashisalive.smartremote.controls.PagerNavigation
import org.prashisalive.smartremote.controls.TouchpadCard
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable

/** The four arrangements of the remote, like the web app's CSS grid for each kind of screen. */
enum class RemoteLayout { PhonePortrait, PhoneLandscape, WidePortrait, WideLandscape }

fun remoteLayout(width: Dp, height: Dp): RemoteLayout {
    val landscape = width > height
    return when {
        landscape && width >= 900.dp && height >= 561.dp -> RemoteLayout.WideLandscape
        !landscape && width >= 700.dp && height >= 700.dp -> RemoteLayout.WidePortrait
        landscape -> RemoteLayout.PhoneLandscape
        else -> RemoteLayout.PhonePortrait
    }
}

/**
 * The main remote (port of `RemoteScreen.swift`):
 * * phone portrait: one column, the two pads in a pager;
 * * phone landscape: controls in a column beside the pager;
 * * tablet portrait: controls and shortcuts side by side, then both pads;
 * * tablet landscape: touchpad, arrow pad and a control rail.
 * The left-handed setting (on by default) mirrors which side the pads sit on.
 *
 * Laid out left-to-right whatever the locale: the arrows and ◀ ▶ are physical directions on the TV.
 */
@Composable
fun RemoteScreen(model: RemoteModel) {
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalContentColor provides Theme.text,
        LocalTextStyle provides TextStyle(fontSize = 15.sp, color = Theme.text),
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(Theme.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val layout = remoteLayout(maxWidth, maxHeight)
            CompositionLocalProvider(LocalCompactControls provides (layout == RemoteLayout.PhoneLandscape)) {
                when (layout) {
                    RemoteLayout.PhonePortrait -> PhonePortrait(model, maxHeight)
                    RemoteLayout.PhoneLandscape -> PhoneLandscape(model, maxWidth, maxHeight)
                    RemoteLayout.WidePortrait -> WidePortrait(model, maxHeight)
                    RemoteLayout.WideLandscape -> WideLandscape(model, maxWidth, maxHeight)
                }
            }
        }
    }
}

@Composable
private fun PhonePortrait(model: RemoteModel, height: Dp) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 440.dp)
                .fillMaxSize()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TopBar(model)
            StatusLine(model)
            NowPlayingBar(model)
            ControlCluster(model, Modifier.height((height * 0.25f).coerceIn(160.dp, 220.dp)))
            PadPager(model, PagerNavigation.DotsAbove, Modifier.weight(1f))
            BottomBar(model)
        }
    }
}

/**
 * Phone landscape: the pad runs the full height and its column is sized to it (about 1.2 × its height, so the arrow
 * pad doesn't float in empty space); the controls take the rest. Pages switch with the pads' corner buttons.
 */
@Composable
private fun PhoneLandscape(model: RemoteModel, width: Dp, height: Dp) {
    val vertical = 8.dp
    val padHeight = height - vertical * 2
    val padsWidth = minOf((padHeight * 1.2f).coerceAtLeast(280.dp), (width - 20.dp) * 0.52f)
    Row(
        Modifier.fillMaxSize().padding(vertical = vertical, horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        val pads: @Composable RowScope.() -> Unit = {
            PadPager(model, PagerNavigation.CornerButtons, Modifier.width(padsWidth).fillMaxHeight())
        }
        val controls: @Composable RowScope.() -> Unit = {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TopBar(model)
                StatusLine(model)
                NowPlayingBar(model)
                ControlCluster(model, Modifier.weight(1f))
                BottomBar(model, Modifier.height(52.dp))
            }
        }
        if (model.settings.leftHanded) {
            pads()
            controls()
        } else {
            controls()
            pads()
        }
    }
}

@Composable
private fun WidePortrait(model: RemoteModel, height: Dp) {
    val leftHanded = model.settings.leftHanded
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 900.dp)
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TopBar(model)
            StatusLine(model)
            NowPlayingBar(model)
            Row(
                Modifier.fillMaxWidth().height((height * 0.26f).coerceIn(220.dp, 300.dp)),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                val controls = @Composable { ControlCluster(model, Modifier.weight(1f).fillMaxHeight()) }
                val quick = @Composable { QuickPanel(model, Modifier.weight(1f).fillMaxHeight()) }
                if (leftHanded) {
                    controls()
                    quick()
                } else {
                    quick()
                    controls()
                }
            }
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                val touchpad = @Composable { TouchpadCard(model, showsPageButton = false, modifier = Modifier.weight(1f).fillMaxHeight()) }
                val dpad = @Composable {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        DPad(model, showsPageButton = false, modifier = Modifier.weight(1f).fillMaxWidth())
                        BottomBar(model)
                    }
                }
                if (leftHanded) {
                    touchpad()
                    dpad()
                } else {
                    dpad()
                    touchpad()
                }
            }
        }
    }
}

@Composable
private fun WideLandscape(model: RemoteModel, width: Dp, height: Dp) {
    val leftHanded = model.settings.leftHanded
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      Column(Modifier.widthIn(max = 1360.dp).fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        NowPlayingBar(model, Modifier.align(Alignment.CenterHorizontally).widthIn(max = 760.dp))
        Row(
            Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            val rail = @Composable {
                Column(Modifier.width(340.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    TopBar(model)
                    StatusLine(model)
                    ControlCluster(model, Modifier.height((height * 0.32f).coerceIn(200.dp, 320.dp)))
                    // While a phone video plays, the now-playing bar has the media keys; drop them here to make room.
                    val casting = model.cast.state.phase.isActive
                    QuickPanel(model, Modifier.height(if (casting) 140.dp else 232.dp), showMedia = !casting)
                    Spacer(Modifier.weight(1f))
                }
            }
            val touchpad = @Composable { TouchpadCard(model, showsPageButton = false, modifier = Modifier.weight(1f).fillMaxHeight()) }
            val dpad = @Composable {
                Column(Modifier.width(minOf(420.dp, width * 0.3f)).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DPad(model, showsPageButton = false, modifier = Modifier.weight(1f).fillMaxWidth())
                    BottomBar(model)
                }
            }
            if (leftHanded) {
                touchpad()
                dpad()
                rail()
            } else {
                rail()
                dpad()
                touchpad()
            }
        }
      }
    }
}

/** Media keys and the most used menu features, for screens with room to show them (web `.quick`). */
@Composable
private fun QuickPanel(model: RemoteModel, modifier: Modifier = Modifier, showMedia: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showMedia) MediaRow(model)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickTile(model, "Type on TV", Icons.Rounded.Keyboard, MenuDestination.Keyboard)
            QuickTile(model, "YouTube link", Icons.Rounded.SmartDisplay, MenuDestination.YouTube)
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickTile(model, "Message", Icons.Rounded.ChatBubbleOutline, MenuDestination.Message)
            QuickTile(model, "Sleep timer", Icons.Rounded.Bedtime, MenuDestination.Sleep)
        }
    }
}

@Composable
private fun RowScope.QuickTile(model: RemoteModel, title: String, icon: ImageVector, destination: MenuDestination) {
    Row(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .pressable(Theme.card, Theme.cardPress, RoundedCornerShape(18.dp)) {
                Haptics.tap()
                model.openMenu(destination)
            }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TileIcon(icon)
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
