package org.prashisalive.smartremote.support

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import java.lang.ref.WeakReference

/**
 * Haptics (port of `Haptics` in `Feedback.swift`), fired on the same frame as the visual change they belong to.
 * Uses the activity's view so the system's own haptic patterns apply. Off when "Haptics" is off in Settings.
 */
object Haptics {
    @Volatile var enabled = true
    private var view: WeakReference<View>? = null

    fun attach(view: View) {
        this.view = WeakReference(view)
    }

    private fun perform(constant: Int) {
        if (!enabled) return
        view?.get()?.performHapticFeedback(constant)
    }

    /** A button press. */
    fun tap() = perform(HapticFeedbackConstants.KEYBOARD_TAP)

    /** Power and other weighty presses. */
    fun heavy() = perform(HapticFeedbackConstants.LONG_PRESS)

    /** Detents: every 10 volume steps, the first move of a slide. */
    fun tick() = perform(HapticFeedbackConstants.CLOCK_TICK)

    /** A drag starting (volume slider, scroll strip). */
    fun grab() = perform(
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.VIRTUAL_KEY,
    )

    fun success() = perform(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)

    fun warning() = perform(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
}
