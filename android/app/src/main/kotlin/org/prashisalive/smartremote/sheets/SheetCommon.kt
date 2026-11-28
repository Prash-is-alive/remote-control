package org.prashisalive.smartremote.sheets

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.smartremote.support.pressable

/*
 * Building blocks shared by the sheets: the counterparts of `SheetPage`, `Hint`, `fieldStyle()`, `MenuIcon`,
 * `TVIcon` and the inset-grouped list look of the iOS sheets.
 */

/** Title bar of a sheet: optional leading control, centred title, "Done" on the right (the iOS toolbar). */
@Composable
internal fun SheetHeader(
    title: String,
    onDone: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    doneLabel: String = "Done",
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 6.dp),
    ) {
        if (leading != null) Box(Modifier.align(Alignment.CenterStart)) { leading() }
        Text(
            title,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 72.dp),
            color = Theme.text,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        TextButton(onClick = onDone, modifier = Modifier.align(Alignment.CenterEnd)) {
            Text(doneLabel, color = Theme.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** A header icon button in the accent colour (refresh, back). */
@Composable
internal fun HeaderIconButton(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = description, tint = if (enabled) Theme.accent else Theme.faint)
    }
}

@Composable
internal fun BackButton(onClick: () -> Unit) =
    HeaderIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onClick)

/** A sheet page with the standard padding, a readable maximum width, and room for the keyboard (`SheetPage`). */
@Composable
internal fun SheetPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/** Small explanatory text (`Hint`). */
@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Theme.muted) {
    Text(text, modifier = modifier, color = color, fontSize = 13.sp, lineHeight = 18.sp)
}

/** The web app's `.field`: a dark pill text field. */
@Composable
internal fun PillField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    textAlign: TextAlign = TextAlign.Start,
    background: Color = Theme.pill,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        singleLine = true,
        textStyle = TextStyle(color = Theme.text, fontSize = 17.sp, textAlign = textAlign),
        cursorBrush = SolidColor(Theme.accent),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(background, CircleShape)
                    .height(46.dp)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        color = Theme.faint,
                        fontSize = 17.sp,
                        maxLines = 1,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                inner()
            }
        },
    )
}

/** A round icon button (Enter, Play, Send). */
@Composable
internal fun CircleIconButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    background: Color = Theme.pill,
    pressed: Color = Theme.pillPress,
    tint: Color = Theme.text,
    size: Dp = 46.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .pressable(background, pressed, CircleShape, enabled = enabled, label = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** A text (and optional icon) button with press feedback (`.buttonStyle(.press())`). */
@Composable
internal fun PressButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    background: Color = Theme.surface,
    pressed: Color = Theme.surfacePress,
    color: Color = Theme.text,
    shape: Shape = CircleShape,
    minHeight: Dp = 40.dp,
    fontSize: Int = 15,
    fontWeight: FontWeight = FontWeight.Normal,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .heightIn(min = minHeight)
            .pressable(background, pressed, shape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) color else color.copy(alpha = 0.4f)
        if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(text, color = tint, fontSize = fontSize.sp, fontWeight = fontWeight, textAlign = TextAlign.Center)
    }
}

/** A rounded-rectangle key (TV buttons, sleep choices, numpad extras). */
@Composable
internal fun KeyButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, minHeight: Dp = 52.dp) =
    PressButton(
        text, onClick, modifier,
        shape = RoundedCornerShape(16.dp), minHeight = minHeight, fontWeight = FontWeight.Medium, enabled = enabled,
    )

/** The menu's square icon (`MenuIcon`). */
@Composable
internal fun MenuIcon(icon: ImageVector, tint: Color = Theme.text) {
    Box(
        Modifier
            .size(34.dp)
            .background(Theme.surface, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** An inset-grouped section: optional header, rounded card, optional footer (iOS `Section` in a `List`). */
@Composable
internal fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                title.uppercase(),
                color = Theme.muted,
                fontSize = 12.sp,
                letterSpacing = 0.4.sp,
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Theme.card),
            content = content,
        )
        if (footer != null) Hint(footer, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
    }
}

@Composable
internal fun CardDivider() =
    HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = Color.White.copy(alpha = 0.08f))

/** One row in a [SectionCard]; tappable when [onClick] is set. */
@Composable
internal fun CardRow(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    background: Color = Color.Transparent,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(background)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 50.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
internal fun TitleSubtitle(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    subtitleColor: Color = Theme.muted,
    titleColor: Color = Theme.text,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = titleColor, fontSize = 17.sp)
        if (!subtitle.isNullOrEmpty()) Text(subtitle, color = subtitleColor, fontSize = 13.sp, lineHeight = 17.sp)
    }
}

/** A settings switch row; the whole row toggles it (`Toggle`). */
@Composable
internal fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    CardRow(Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange)) {
        TitleSubtitle(title, subtitle, Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Theme.accent,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = Theme.surface,
                uncheckedThumbColor = Theme.muted,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
internal fun LoadingRow(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Theme.muted, strokeWidth = 2.dp)
        Text(text, color = Theme.muted, fontSize = 15.sp)
    }
}

/** App and input icons, decoded once per process (`IconCache`). */
internal object IconCache {
    private val images = LruCache<String, ImageBitmap>(200)
    operator fun get(id: String): ImageBitmap? = images.get(id)
    operator fun set(id: String, image: ImageBitmap) {
        images.put(id, image)
    }
}

/** An app or input icon from the TV, with the first letter of the name as a fallback (`TVIcon`). */
@Composable
internal fun TVIcon(model: RemoteModel, itemID: String, name: String, modifier: Modifier = Modifier, background: Color? = null) {
    var image by remember(itemID) { mutableStateOf(IconCache[itemID]) }
    LaunchedEffect(itemID) {
        if (image != null) return@LaunchedEffect
        val bytes = runCatching { model.controller.icon(itemID) }.getOrNull() ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } ?: return@LaunchedEffect
        IconCache[itemID] = decoded
        image = decoded
    }
    Box(modifier.background(background ?: Theme.surface), contentAlignment = Alignment.Center) {
        val loaded = image
        if (loaded != null) {
            Image(loaded, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Text(name.take(1).uppercase(), color = Theme.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
