package org.prashisalive.smartremote.support

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Colours and shapes from `frontend/css/styles.css` (port of `Theme.swift`), so the app looks like the web remote. */
object Theme {
    val bg = Color(0xFF232325)
    val surface = Color(0xFF48484B)
    val surfacePress = Color(0xFF5C5C60)
    val card = Color(0xFF2C2C2F)
    val cardPress = Color(0xFF38383B)
    val sheet = Color(0xFF222224)
    val pad = Color(0xFF18181A)
    val pill = Color(0xFF0C0C0D)
    val pillPress = Color(0xFF1E1E20)
    val text = Color(0xFFF2F2F3)
    val muted = Color(0xFF8E8E93)
    val faint = Color(0xFF5A5A5F)
    val accent = Color(0xFF8B97FF)
    val power = Color(0xFFE5483E)
    val powerPress = Color(0xFFC93B32)
    val ok = Color(0xFF34C759)
    val danger = Color(0xFFFF6B61)
    val mutedBackground = Color(0xFF5A2A2A)
    val mutedForeground = Color(0xFFFFB4AE)
    val keyRed = Color(0xFFF0588D)
    val keyGreen = Color(0xFF3D9C94)
    val keyYellow = Color(0xFFF0913A)
    val keyBlue = Color(0xFF3F8FE0)

    /** Press feedback: critically damped, quick. */
    fun <T> pressSpring() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1_400f)

    /** Layout and value changes. */
    fun <T> moveSpring() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

    /** Movement (dp) after which a press counts as a slide or swipe and is cancelled. */
    const val CANCEL_DISTANCE_DP = 12f

    /** A CSS colour from the TV ("#1A1A1A" or "#fff"), or null. */
    fun css(text: String?): Color? {
        var hex = text?.trim()?.removePrefix("#")?.takeIf { text.trim().startsWith("#") } ?: return null
        if (hex.length == 3) hex = hex.map { "$it$it" }.joinToString("")
        val value = hex.takeIf { it.length == 6 }?.toLongOrNull(16) ?: return null
        return Color(0xFF000000 or value)
    }
}

/** Always dark, like the web app. */
@Composable
fun SmartRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Theme.accent,
            onPrimary = Color(0xFF10132E),
            background = Theme.bg,
            onBackground = Theme.text,
            surface = Theme.sheet,
            onSurface = Theme.text,
            surfaceVariant = Theme.card,
            onSurfaceVariant = Theme.muted,
            surfaceContainer = Theme.card,
            surfaceContainerHigh = Theme.card,
            surfaceContainerLow = Theme.sheet,
            error = Theme.danger,
            outline = Theme.faint,
        ),
        content = content,
    )
}
