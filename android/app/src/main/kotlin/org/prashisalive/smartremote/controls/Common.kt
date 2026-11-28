package org.prashisalive.smartremote.controls

import android.provider.Settings
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs

/**
 * Phone landscape: slightly smaller round buttons and bars, as the web app's landscape CSS
 * (`compactControls` in `RemoteScreen.swift`).
 */
val LocalCompactControls = staticCompositionLocalOf { false }

/**
 * Rubber-band resistance: the further past the boundary, the less the content follows (`rubberband` in
 * `PadPager.swift`).
 */
fun rubberband(overshoot: Float, dimension: Float, constant: Float = 0.55f): Float {
    val sign = if (overshoot < 0) -1f else 1f
    val distance = abs(overshoot)
    return sign * (distance * dimension * constant) / (dimension + constant * distance)
}

/** An upward-pointing triangle filling its bounds (`Triangle` in `DPadView.swift`). */
val TriangleShape = GenericShape { size, _ ->
    moveTo(size.width / 2, 0f)
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

/** True when the system's animations are off (Developer options or accessibility "Remove animations"). */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** Spoken label for an icon-only control. */
fun Modifier.describe(text: String): Modifier = semantics { contentDescription = text }

/** Spring stiffness for a critically damped SwiftUI spring with the given `response` (seconds). */
fun stiffnessFor(responseSeconds: Float): Float {
    val omega = 2 * Math.PI.toFloat() / responseSeconds
    return omega * omega
}
