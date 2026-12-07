package org.prashisalive.smartremote.sheets

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.TvOff
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.prashisalive.smartremote.app.MenuDestination
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.tvkit.SleepTimer
import org.prashisalive.tvkit.TVPower
import org.prashisalive.tvkit.media.CastPhase
import java.text.Normalizer

/** A menu row (`MenuSheet.Row`): a feature page, or (with no destination) the screen on/off action. */
private data class MenuRow(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val keywords: String,
    val destination: MenuDestination?,
    val highlighted: Boolean = false,
)

/** Controls inside the pages that search can jump to (the web's `data-search`). */
private data class MenuControl(val label: String, val keywords: String, val destination: MenuDestination)

private val controls = listOf(
    MenuControl("Voice search", "microphone speech dictation", MenuDestination.Keyboard),
    MenuControl("Choose a video", "mp4 file local phone stream cast dlna upnp", MenuDestination.LocalVideo),
    MenuControl("Rewind", "back seek", MenuDestination.Playback),
    MenuControl("Play", "resume", MenuDestination.Playback),
    MenuControl("Pause", "hold", MenuDestination.Playback),
    MenuControl("Fast forward", "seek skip", MenuDestination.Playback),
    MenuControl("Stop", "", MenuDestination.Playback),
    MenuControl("TV Settings", "picture sound tv menu", MenuDestination.TVButtons),
    MenuControl("Info", "information details", MenuDestination.TVButtons),
    MenuControl("Exit", "close quit", MenuDestination.TVButtons),
    MenuControl("Guide", "epg programme schedule", MenuDestination.TVButtons),
    MenuControl("Channel list", "channels", MenuDestination.TVButtons),
    MenuControl("Reconnect to TV", "connection pair status", MenuDestination.Settings),
    MenuControl("TV address", "ip mac wake find discover network", MenuDestination.Settings),
    MenuControl("Pointer speed", "mouse cursor sensitivity touchpad", MenuDestination.Settings),
    MenuControl("Scroll speed", "scrolling touchpad", MenuDestination.Settings),
    MenuControl("Left-handed layout", "left hand lefty scroll bar side mirror", MenuDestination.Settings),
    MenuControl("Natural scrolling", "scroll direction reverse invert", MenuDestination.Settings),
    MenuControl("Haptics", "vibration buzz feedback", MenuDestination.Settings),
    MenuControl("Phone volume buttons", "volume keys hardware side buttons", MenuDestination.Settings),
    MenuControl("TV pairing", "pair unpair pairing forget remove key allow reset disconnect new tv", MenuDestination.Settings),
    MenuControl("Local network access", "permission privacy nearby devices", MenuDestination.Settings),
    MenuControl("Demo TV", "try pretend sample", MenuDestination.Settings),
    MenuControl("Run diagnosis", "diagnostics debug log report problem help support", MenuDestination.Settings),
)

internal fun MenuDestination.title(): String = when (this) {
    MenuDestination.Keyboard -> "Type on TV"
    MenuDestination.YouTube -> "Play a YouTube link"
    MenuDestination.LocalVideo -> "Play a video from this phone"
    MenuDestination.Message -> "Message on TV"
    MenuDestination.Playback -> "Playback"
    MenuDestination.Sleep -> "Sleep timer"
    MenuDestination.TVButtons -> "More TV buttons"
    MenuDestination.About -> "About TV"
    MenuDestination.Settings -> "Settings"
}

private fun normalize(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

/**
 * ☰ Menu: every other feature is a row that opens its own page (web `#sheet-menu`), with search over rows and
 * the controls inside the pages. The pages form a small back stack in [RemoteModel.menuPath]; system back and
 * the header's arrow pop it. Port of `MenuSheet.swift`.
 */
@Composable
fun MenuSheet(model: RemoteModel) {
    val path = model.menuPath
    val current = path.lastOrNull()
    BackHandler(enabled = current != null) { model.menuPath = path.dropLast(1) }

    Column(
        Modifier
            .fillMaxWidth()
            .fillMaxHeight(),
    ) {
        SheetHeader(
            title = current?.title() ?: "Menu",
            onDone = { model.sheet = null },
            leading = if (current != null) ({ BackButton { model.menuPath = path.dropLast(1) } }) else null,
        )
        AnimatedContent(
            targetState = current,
            transitionSpec = {
                val forward = targetState != null // into a page; null means back to the list
                val enter = slideInHorizontally(tween(260)) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(200))
                val exit = slideOutHorizontally(tween(260)) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(150))
                enter togetherWith exit
            },
            label = "menu",
            modifier = Modifier.weight(1f),
        ) { destination ->
            Box(Modifier.fillMaxWidth().fillMaxHeight()) {
                if (destination == null) {
                    MenuList(model) { model.menuPath = model.menuPath + it }
                } else {
                    DestinationPage(model, destination)
                }
            }
        }
    }
}

@Composable
private fun DestinationPage(model: RemoteModel, destination: MenuDestination) {
    when (destination) {
        MenuDestination.Keyboard -> TypeOnTVPage(model)
        MenuDestination.YouTube -> YouTubePage(model)
        MenuDestination.LocalVideo -> LocalPlaybackPage(model)
        MenuDestination.Message -> MessagePage(model)
        MenuDestination.Playback -> PlaybackPage(model)
        MenuDestination.Sleep -> SleepTimerPage(model)
        MenuDestination.TVButtons -> TVButtonsPage(model)
        MenuDestination.About -> AboutTVPage(model, Modifier.fillMaxWidth().fillMaxHeight())
        MenuDestination.Settings -> SettingsPage(model, Modifier.fillMaxWidth().fillMaxHeight())
    }
}

@Composable
private fun MenuList(model: RemoteModel, open: (MenuDestination) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val words = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun matches(text: String): Boolean {
        val haystack = normalize(text)
        return words.all { it in haystack }
    }

    val screenOff = model.status.power == TVPower.ScreenOff
    val timer = model.sleepTimer
    val cast = model.cast.state
    val groups = listOf(
        listOf(
            MenuRow("Type on TV", "Live typing and voice search", Icons.Rounded.Keyboard, "keyboard text search voice dictation speak", MenuDestination.Keyboard),
            MenuRow("Play a YouTube link", "Paste a link, it plays on the TV", Icons.Rounded.SmartDisplay, "video link url play cast share", MenuDestination.YouTube),
            MenuRow(
                "Play a video from this phone",
                when {
                    cast.phase.isActive -> "${if (cast.phase == CastPhase.Paused) "Paused" else "Playing"}: ${cast.title.orEmpty()}"
                    else -> "Stream an MP4 to the TV, with seek controls"
                },
                Icons.Rounded.VideoFile, "local file mp4 movie stream cast dlna upnp bubbleupnp media phone gallery",
                MenuDestination.LocalVideo,
                highlighted = cast.phase.isActive,
            ),
            MenuRow("Message on TV", "Pop up a message on the screen", Icons.Rounded.ChatBubbleOutline, "toast notification text popup alert", MenuDestination.Message),
            MenuRow("Playback", "Play, pause, rewind, fast forward", Icons.Rounded.PlayCircleOutline, "play pause stop rewind fast forward media", MenuDestination.Playback),
        ),
        listOf(
            MenuRow(
                "Sleep timer",
                timer?.let { "Turns off in ${SleepTimer.format(it.remainingMillis(System.currentTimeMillis()))}" } ?: "Off",
                Icons.Rounded.Bedtime, "timer auto off shutdown bedtime", MenuDestination.Sleep,
                highlighted = timer != null,
            ),
            MenuRow(
                if (screenOff) "Screen on" else "Screen off",
                if (screenOff) "The screen is off · tap to turn it on" else "Picture off, sound keeps playing",
                if (screenOff) Icons.Rounded.Tv else Icons.Rounded.TvOff,
                "display picture blank audio music black", null,
                highlighted = screenOff,
            ),
            MenuRow("More TV buttons", "TV settings, info, exit, guide", Icons.Rounded.SettingsRemote, "menu info exit guide channel list", MenuDestination.TVButtons),
        ),
        listOf(
            MenuRow("About TV", "Model, firmware, network, inputs", Icons.Rounded.Info, "info information details model firmware software version serial number mac address ip network hardware specs brand", MenuDestination.About),
            MenuRow("Settings", "TV address, pairing, pointer, scrolling", Icons.Rounded.Settings, "preferences connection reconnect pointer scroll vibration haptics ip volume", MenuDestination.Settings),
        ),
    )
    val hits = if (words.isEmpty()) emptyList() else controls.filter { matches("${it.label} ${it.keywords}") }
    val shownGroups = groups
        .map { group -> group.filter { words.isEmpty() || matches("${it.title} ${it.subtitle} ${it.keywords}") } }
        .filter { it.isNotEmpty() }

    Column(Modifier.fillMaxWidth().imePadding()) {
        SearchField(query, { query = it }, "Search features and settings", Modifier.padding(horizontal = 16.dp))
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (hits.isNotEmpty()) {
                item(key = "hits") {
                    SectionCard {
                        hits.forEachIndexed { index, hit ->
                            if (index > 0) CardDivider()
                            CardRow(onClick = { open(hit.destination) }) {
                                TitleSubtitle(hit.label, "In ${hit.destination.title()}", Modifier.weight(1f))
                                Chevron()
                            }
                        }
                    }
                }
            }
            items(shownGroups, key = { it.first().title }) { group ->
                SectionCard {
                    group.forEachIndexed { index, row ->
                        if (index > 0) CardDivider()
                        CardRow(onClick = {
                            val destination = row.destination
                            if (destination != null) {
                                open(destination)
                            } else {
                                model.setScreen(on = screenOff)
                                model.sheet = null
                            }
                        }) {
                            MenuIcon(row.icon)
                            TitleSubtitle(
                                row.title, row.subtitle, Modifier.weight(1f),
                                subtitleColor = if (row.highlighted) Theme.accent else Theme.muted,
                            )
                            if (row.destination != null) Chevron()
                        }
                    }
                }
            }
            if (words.isNotEmpty() && hits.isEmpty() && shownGroups.isEmpty()) {
                item(key = "none") {
                    Text(
                        "Nothing matches. Try another word.",
                        color = Theme.muted,
                        fontSize = 15.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun Chevron() {
    Icon(
        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = Theme.faint,
        modifier = Modifier.padding(start = 4.dp),
    )
}
