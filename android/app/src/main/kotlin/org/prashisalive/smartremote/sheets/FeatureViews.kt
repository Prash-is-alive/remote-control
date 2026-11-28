package org.prashisalive.smartremote.sheets

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.KeyboardEdit
import org.prashisalive.tvkit.RemoteButton
import org.prashisalive.tvkit.SleepTimer
import org.prashisalive.tvkit.TVController
import org.prashisalive.tvkit.TVError
import org.prashisalive.tvkit.TVInfo

/** Asks for focus (and the keyboard) when a page opens. */
@Composable
private fun rememberAutoFocus(): FocusRequester {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        delay(250) // let the sheet settle first
        runCatching { requester.requestFocus() }
        keyboard?.show()
    }
    return requester
}

/**
 * Live typing: edits in the phone's text field are mirrored into the TV's focused text field by diffing against
 * what the TV already has and sending only "delete N" and "insert text" (port of `TypeOnTVView`).
 */
@Composable
internal fun TypeOnTVPage(model: RemoteModel) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var onTV by rememberSaveable { mutableStateOf("") }
    var hint by remember { mutableStateOf("Open a search box on the TV first. Text appears there as you type.") }
    val focus = rememberAutoFocus()
    val voice = remember { VoiceInput(context) }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, ProcessLifecycleOwner.get()) { voice.stop() }

    fun sync(new: String) {
        val edit = KeyboardEdit.between(onTV, new)
        text = new
        onTV = new
        model.sendKeyboard(edit)
    }

    fun pressEnter() {
        Haptics.tap()
        model.sendKeyboard(KeyboardEdit(0, ""), enter = true)
        text = ""
        onTV = ""
        runCatching { focus.requestFocus() } // keep the keyboard up
        hint = "Sent. Keep typing for a new search."
    }

    fun clear() {
        Haptics.tap()
        model.sendKeyboard(KeyboardEdit(onTV.codePointCount(0, onTV.length), ""))
        text = ""
        onTV = ""
        runCatching { focus.requestFocus() }
    }

    fun listen() = voice.toggle { heard ->
        sync(heard)
        pressEnter()
    }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else voice.permissionDenied()
    }

    SheetPage {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PillField(
                value = text,
                onValueChange = ::sync,
                placeholder = "Start typing…",
                modifier = Modifier.weight(1f),
                focusRequester = focus,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { pressEnter() }),
            )
            CircleIconButton(Icons.AutoMirrored.Rounded.KeyboardReturn, "Press Enter on TV", onClick = ::pressEnter)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PressButton(
                text = if (voice.isListening) "Listening…" else "Voice",
                icon = if (voice.isListening) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                onClick = {
                    Haptics.tap()
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (granted || voice.isListening) listen() else microphone.launch(Manifest.permission.RECORD_AUDIO)
                },
                background = if (voice.isListening) Theme.power else Theme.surface,
                modifier = Modifier.weight(1f),
            )
            PressButton("Clear", ::clear, Modifier.weight(1f))
        }
        if (voice.isListening && voice.partial.isNotEmpty()) Hint("“${voice.partial}”", color = Theme.text)
        Hint(voice.message ?: hint)
    }
}

/** Paste a YouTube link and it plays on the TV (port of `YouTubeView`). */
@Composable
internal fun YouTubePage(model: RemoteModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val focus = rememberAutoFocus()

    fun play(text: String = link) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            runCatching { focus.requestFocus() }
            return
        }
        Haptics.tap()
        sending = true
        scope.launch {
            if (model.playYouTube(trimmed)) {
                link = ""
                model.sheet = null
            }
            sending = false
        }
    }

    SheetPage {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PillField(
                value = link,
                onValueChange = { link = it },
                placeholder = "Paste a youtube.com or youtu.be link",
                modifier = Modifier.weight(1f),
                focusRequester = focus,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { play() }),
            )
            CircleIconButton(
                Icons.Rounded.PlayArrow, "Play on TV",
                background = Theme.power, pressed = Theme.powerPress, tint = Color.White,
                enabled = !sending, onClick = { play() },
            )
        }
        PressButton(
            "Paste and play",
            icon = Icons.Rounded.ContentPaste,
            enabled = !sending,
            onClick = {
                scope.launch {
                    val pasted = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (pasted.isBlank()) {
                        model.show("Nothing to paste")
                    } else {
                        link = pasted
                        play(pasted)
                    }
                }
            },
            modifier = Modifier.align(Alignment.Start),
        )
        Hint("Works with youtube.com, youtu.be, Shorts and live links.")
    }
}

/**
 * A short message in the corner of the TV screen. The field and keyboard stay up after sending, so several
 * messages can go out in a row (port of `MessageView`).
 */
@Composable
internal fun MessagePage(model: RemoteModel) {
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf("") }
    val focus = rememberAutoFocus()

    fun send() {
        val text = message.trim()
        runCatching { focus.requestFocus() }
        if (text.isEmpty()) return
        Haptics.tap()
        message = "" // cleared now, restored if sending fails
        scope.launch { if (!model.sendMessage(text)) message = text }
    }

    SheetPage {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PillField(
                value = message,
                onValueChange = { message = it.take(TVController.TOAST_MAX_CHARACTERS) },
                placeholder = "e.g. Dinner's ready!",
                modifier = Modifier.weight(1f),
                focusRequester = focus,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            CircleIconButton(Icons.AutoMirrored.Rounded.Send, "Show message on TV", onClick = ::send)
        }
        Hint("Shows for a few seconds in the corner of the TV screen.")
    }
}

/** Play, pause, rewind, fast forward, stop (`PlaybackView` + `MediaRow`). */
@Composable
internal fun PlaybackPage(model: RemoteModel) {
    SheetPage {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MediaKey(Icons.Rounded.FastRewind, "Rewind", Modifier.weight(1f)) { model.press(RemoteButton.Rewind) }
            MediaKey(Icons.Rounded.PlayArrow, "Play", Modifier.weight(1f)) { model.press(RemoteButton.Play) }
            MediaKey(Icons.Rounded.Pause, "Pause", Modifier.weight(1f)) { model.press(RemoteButton.Pause) }
            MediaKey(Icons.Rounded.FastForward, "Fast forward", Modifier.weight(1f)) { model.press(RemoteButton.FastForward) }
            MediaKey(Icons.Rounded.Stop, "Stop", Modifier.weight(1f)) { model.press(RemoteButton.Stop) }
        }
        Hint("Works with apps that support the remote's playback keys.")
    }
}

@Composable
private fun MediaKey(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(52.dp)
            .pressable(shape = RoundedCornerShape(16.dp), label = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Theme.text, modifier = Modifier.size(24.dp))
    }
}

/** TV Settings, Info, Exit, Guide, Channel list (`TVButtonsView`). */
@Composable
internal fun TVButtonsPage(model: RemoteModel) {
    SheetPage {
        val keys = listOf(
            "TV Settings" to RemoteButton.Menu, "Info" to RemoteButton.Info,
            "Exit" to RemoteButton.Exit, "Guide" to RemoteButton.Guide,
            "Channel list" to RemoteButton.List,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (title, button) -> KeyButton(title, { model.press(button) }, Modifier.weight(1f)) }
                    if (pair.size == 1) Box(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Sleep timer choices (port of `SleepTimerView`). Unlike iOS, an alarm turns the TV off at the deadline even when
 * Remote is closed, so the warning here is about Android's battery saving instead.
 */
@Composable
internal fun SleepTimerPage(model: RemoteModel) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    fun set(minutes: Int?) {
        busy = true
        scope.launch {
            try {
                model.setSleepTimer(minutes)
            } finally {
                busy = false
                model.sheet = null
            }
        }
    }

    val timer = model.sleepTimer
    SheetPage {
        Hint(
            when {
                timer == null -> "The TV turns itself off when the timer ends."
                timer.mode == SleepTimer.Mode.OnTV ->
                    "The TV turns off in ${SleepTimer.format(timer.remainingMillis(now))}. The TV runs this timer itself."
                else -> "The TV turns off in ${SleepTimer.format(timer.remainingMillis(now))}."
            },
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SleepTimer.choices.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { minutes ->
                        KeyButton(sleepLabel(minutes), { set(minutes) }, Modifier.weight(1f), enabled = !busy)
                    }
                    if (pair.size == 1) Box(Modifier.weight(1f))
                }
            }
        }
        if (timer != null) {
            PressButton(
                "Turn off sleep timer", { set(null) },
                Modifier.fillMaxWidth().padding(top = 4.dp),
                color = Theme.danger, minHeight = 48.dp, enabled = !busy,
            )
        }
        if (timer?.mode != SleepTimer.Mode.OnTV) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Theme.card, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = Theme.keyYellow, modifier = Modifier.size(18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Hint(
                        "Remote turns the TV off when the time is up, even if the app is closed, and lets you know with a " +
                            "notification. Android may hold it back a few minutes to save battery. If it runs late, allow " +
                            "Remote to run in the background (on Xiaomi phones: turn on Autostart for Remote).",
                    )
                    Text(
                        "App settings",
                        color = Theme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.pressable(Color.Transparent, Theme.cardPress, RoundedCornerShape(6.dp), onClick = model::openSystemSettings),
                    )
                }
            }
        }
    }
}

private fun sleepLabel(minutes: Int) = when (minutes) {
    60 -> "1 hour"
    90 -> "1.5 hours"
    120 -> "2 hours"
    else -> "$minutes min"
}

/** About TV: renders whatever sections the TV reports (port of `AboutTVView`). */
@Composable
internal fun AboutTVPage(model: RemoteModel, modifier: Modifier = Modifier) {
    var info by remember { mutableStateOf<TVInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(reload) {
        loading = true
        try {
            info = model.controller.info()
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = TVError.from(e).message
        }
        loading = false
    }

    LazyColumn(
        modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        val current = info
        when {
            current != null -> {
                items(current.sections, key = { it.title }) { section ->
                    SectionCard(title = section.title) {
                        section.items.forEachIndexed { index, item ->
                            if (index > 0) CardDivider()
                            CardRow {
                                Text(item.label, color = Theme.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                                SelectionContainer(Modifier.weight(1.2f)) {
                                    Text(item.value, color = Theme.muted, fontSize = 16.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
                if (current.errors.isNotEmpty()) {
                    item { Hint("Some details couldn't be read: ${current.errors.joinToString("; ")}", Modifier.padding(horizontal = 16.dp)) }
                }
            }
            error != null -> item { Text(error.orEmpty(), color = Theme.muted, modifier = Modifier.padding(16.dp)) }
            else -> item { LoadingRow("Reading TV info…", Modifier.padding(16.dp)) }
        }
        if (current != null || error != null) {
            item {
                PressButton(
                    if (loading) "Refreshing…" else "Refresh", { reload++ },
                    Modifier.fillMaxWidth(), enabled = !loading, minHeight = 44.dp,
                )
            }
        }
    }
}
