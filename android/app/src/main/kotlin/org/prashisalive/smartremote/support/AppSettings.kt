package org.prashisalive.smartremote.support

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.prashisalive.tvkit.SleepTimer
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * Per-phone preferences (the web app's `remoteSettings`) plus the TV address (port of `AppSettings.swift`).
 * Backed by SharedPreferences and Compose state, so screens update when a setting changes.
 */
class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var pointerSpeed by pref(1.5f)
    var scrollSpeed by pref(1.0f)
    var naturalScrolling by pref(true)
    var haptics by pref(true) { Haptics.enabled = it }

    /** Scroll strip and ◀ ▶ on the left of the touchpad; in landscape the pads sit on the left. */
    var leftHanded by pref(true)

    /** Last pad page (0 touchpad, 1 arrow pad). */
    var page by pref(0)
    var tvHost by pref("")
    var tvMAC by pref("")

    /** Talk to the built-in demo TV instead of a real one. */
    var demoMode by pref(false)

    /** The phone's volume buttons change the TV's volume while the remote is open. */
    var volumeKeys by pref(true)

    /** The local network permission prompt was shown once (after that, a denial is only fixable in Settings). */
    var localNetworkAsked by pref(false)

    private var sleepTimerEnd by pref(0L)
    private var sleepTimerOnTV by pref(false)

    init {
        Haptics.enabled = haptics
    }

    val isConfigured: Boolean get() = demoMode || isValidIPv4(tvHost)

    var sleepTimer: SleepTimer?
        get() = sleepTimerEnd.takeIf { it > 0 }?.let { SleepTimer(it, if (sleepTimerOnTV) SleepTimer.Mode.OnTV else SleepTimer.Mode.InApp) }
        set(value) {
            sleepTimerOnTV = value?.mode == SleepTimer.Mode.OnTV
            sleepTimerEnd = value?.endsAtMillis ?: 0L
        }

    companion object {
        fun isValidIPv4(text: String): Boolean {
            val parts = text.split('.')
            return parts.size == 4 && parts.all { part ->
                val n = part.toIntOrNull()
                n != null && n in 0..255 && n.toString() == part
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(default: T, onChange: (T) -> Unit = {}) = object : ReadWriteProperty<Any, T> {
        private var state: androidx.compose.runtime.MutableState<T>? = null

        private fun read(key: String): T = when (default) {
            is Boolean -> prefs.getBoolean(key, default)
            is Int -> prefs.getInt(key, default)
            is Long -> prefs.getLong(key, default)
            is Float -> prefs.getFloat(key, default)
            is String -> prefs.getString(key, default)
            else -> error("Unsupported preference type")
        } as T

        private fun stateFor(property: KProperty<*>) = state ?: mutableStateOf(read(property.name)).also { state = it }

        override fun getValue(thisRef: Any, property: KProperty<*>): T = stateFor(property).value

        override fun setValue(thisRef: Any, property: KProperty<*>, value: T) {
            val s = stateFor(property)
            if (s.value == value) return
            s.value = value
            prefs.edit {
                when (value) {
                    is Boolean -> putBoolean(property.name, value)
                    is Int -> putInt(property.name, value)
                    is Long -> putLong(property.name, value)
                    is Float -> putFloat(property.name, value)
                    is String -> putString(property.name, value)
                }
            }
            onChange(value)
        }
    }
}
