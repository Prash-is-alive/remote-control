package org.prashisalive.smartremote.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable
import org.prashisalive.tvkit.RemoteButton
import org.prashisalive.tvkit.TVApp
import org.prashisalive.tvkit.TVError
import org.prashisalive.tvkit.TVInput

/** Apps (bottom bar): installed apps with search; the app on screen is outlined. Port of `AppsSheet`. */
@Composable
fun AppsSheet(model: RemoteModel) {
    var apps by remember { mutableStateOf<List<TVApp>>(emptyList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        try {
            apps = model.controller.listApps()
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = TVError.from(e).message
        }
        loading = false
    }

    Column(
        Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .imePadding(),
    ) {
        SheetHeader(
            "Apps",
            onDone = { model.sheet = null },
            leading = { HeaderIconButton(Icons.Rounded.Refresh, "Refresh apps", enabled = !loading) { reload++ } },
        )
        SearchField(query, { query = it }, "Search apps", Modifier.padding(horizontal = 16.dp))
        val shown = apps.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }
        when {
            loading && apps.isEmpty() -> CenteredMessage { LoadingRow("Loading apps…") }
            error != null && apps.isEmpty() -> CenteredMessage { Text(error.orEmpty(), color = Theme.muted, textAlign = TextAlign.Center) }
            shown.isEmpty() -> CenteredMessage { Text("No apps match.", color = Theme.muted) }
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 82.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(shown, key = { it.id }) { app ->
                    AppTile(model, app, running = app.id == model.status.appID) { model.launch(app) }
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 40.dp, start = 24.dp, end = 24.dp),
        contentAlignment = Alignment.TopCenter,
    ) { content() }
}

/** The search pill at the top of the menu and apps sheets (`.searchable`). */
@Composable
internal fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .background(Theme.card, RoundedCornerShape(12.dp))
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = Theme.muted, modifier = Modifier.size(20.dp))
        PillField(
            value, onValueChange, placeholder,
            modifier = Modifier.weight(1f),
            background = Color.Transparent,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
    }
}

/** One app in the grid (`AppTile` with `TileStyle`). */
@Composable
private fun AppTile(model: RemoteModel, app: TVApp, running: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, Theme.pressSpring(), label = "tile")
    Column(
        Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (pressed) 0.85f else 1f
            }
            .clickable(interaction, indication = null, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = app.title + if (running) ", on screen" else "" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val shape = RoundedCornerShape(16.dp)
        TVIcon(
            model, app.id, app.title,
            background = Theme.css(app.backgroundColor),
            modifier = Modifier
                .size(64.dp)
                .clip(shape)
                .border(if (running) 2.5.dp else 1.dp, if (running) Theme.accent else Color.White.copy(alpha = 0.06f), shape),
        )
        Text(
            app.title,
            color = Theme.text,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** HDMI / AV sources, with the current one highlighted. Port of `InputsSheet`. */
@Composable
fun InputsSheet(model: RemoteModel) {
    var inputs by remember { mutableStateOf<List<TVInput>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        try {
            inputs = model.controller.listInputs()
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = TVError.from(e).message
        }
        loading = false
    }

    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        SheetHeader("Inputs", onDone = { model.sheet = null })
        when {
            loading && inputs.isEmpty() -> CenteredMessage { LoadingRow("Loading inputs…") }
            error != null && inputs.isEmpty() -> CenteredMessage { Text(error.orEmpty(), color = Theme.muted, textAlign = TextAlign.Center) }
            inputs.isEmpty() -> CenteredMessage { Text("The TV reports no inputs.", color = Theme.muted) }
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                modifier = Modifier.heightIn(max = 560.dp),
            ) {
                itemsIndexed(inputs, key = { _, it -> it.id }) { index, input ->
                    val current = input.appID != null && input.appID == model.status.appID
                    val first = index == 0
                    val last = index == inputs.lastIndex
                    val shape = RoundedCornerShape(
                        topStart = if (first) 14.dp else 0.dp, topEnd = if (first) 14.dp else 0.dp,
                        bottomStart = if (last) 14.dp else 0.dp, bottomEnd = if (last) 14.dp else 0.dp,
                    )
                    Column(Modifier.clip(shape)) {
                        CardRow(
                            modifier = Modifier.semantics { selected = current },
                            onClick = { model.switchInput(input) },
                            background = if (current) Theme.cardPress else Theme.card,
                        ) {
                            TVIcon(
                                model, input.id, input.label,
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)),
                            )
                            Text(input.label, color = Theme.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            InputBadge(current, input.connected)
                            if (current) Icon(Icons.Rounded.Check, contentDescription = "Current input", tint = Theme.accent)
                        }
                        if (!last) Box(Modifier.background(Theme.card)) { CardDivider() }
                    }
                }
            }
        }
    }
}

/** "On screen", "Plugged in" or "Empty", like About TV's input rows. */
@Composable
private fun InputBadge(onScreen: Boolean, connected: Boolean) {
    val (text, color) = when {
        onScreen -> "On screen" to Theme.accent
        connected -> "Plugged in" to Theme.ok
        else -> "Empty" to Theme.faint
    }
    if (onScreen || connected) {
        Text(
            text,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .background(color.copy(alpha = 0.18f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    } else {
        Text(text, color = color, fontSize = 12.sp)
    }
}

/** 1–9, dash, 0, more keys; colour keys. Port of `NumpadSheet`. */
@Composable
fun NumpadSheet(model: RemoteModel) {
    var extra by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (row in 0 until 3) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (col in 1..3) {
                        val n = row * 3 + col
                        Digit("$n", Modifier.weight(1f)) { RemoteButton.digit(n)?.let(model::press) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Digit("-", Modifier.weight(1f), label = "Dash") { model.press(RemoteButton.Dash) }
                Digit("0", Modifier.weight(1f)) { model.press(RemoteButton.Digit0) }
                Digit("•••", Modifier.weight(1f), label = if (extra) "Fewer keys" else "More keys") {
                    Haptics.tap()
                    extra = !extra
                }
            }
        }
        AnimatedVisibility(
            visible = extra,
            enter = expandVertically(Theme.moveSpring()) + fadeIn(),
            exit = shrinkVertically(Theme.moveSpring()) + fadeOut(),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("List" to RemoteButton.List, "Info" to RemoteButton.Info, "CC" to RemoteButton.CC, "Exit" to RemoteButton.Exit)
                    .forEach { (title, button) ->
                        KeyButton(title, { model.press(button) }, Modifier.weight(1f), minHeight = 48.dp)
                    }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ColorKey(Theme.keyRed, "Red", 1, Modifier.weight(1f)) { model.press(RemoteButton.Red) }
            ColorKey(Theme.keyGreen, "Green", 2, Modifier.weight(1f)) { model.press(RemoteButton.Green) }
            ColorKey(Theme.keyYellow, "Yellow", 3, Modifier.weight(1f)) { model.press(RemoteButton.Yellow) }
            ColorKey(Theme.keyBlue, "Blue", 4, Modifier.weight(1f)) { model.press(RemoteButton.Blue) }
        }
        Spacer(Modifier.size(4.dp))
    }
}

@Composable
private fun Digit(text: String, modifier: Modifier = Modifier, label: String? = null, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = 62.dp)
            .pressable(Color.Transparent, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp), onClick = onClick)
            .semantics { contentDescription = label ?: text },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Theme.text, fontSize = 28.sp)
    }
}

@Composable
private fun ColorKey(color: Color, name: String, dots: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .heightIn(min = 44.dp)
            .pressable(color, color.copy(alpha = 0.8f), CircleShape, onClick = onClick)
            .semantics { contentDescription = name },
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(dots) { Box(Modifier.size(5.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape)) }
    }
}
