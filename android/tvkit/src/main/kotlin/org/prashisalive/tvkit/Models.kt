package org.prashisalive.tvkit

import kotlinx.serialization.json.JsonElement

/** Port of `Models.swift`. */
enum class TVPower(val raw: String) {
    On("on"), ScreenOff("screenOff"), Off("off");

    companion object {
        /** `POWER_STATES` in `backend/services/status.py`. Unknown states count as on. */
        fun fromWebOS(state: String): TVPower = when (state) {
            "Screen Off" -> ScreenOff
            "Active Standby", "Suspend", "Power Off" -> Off
            else -> On // "Active", "Screen Saver", anything new
        }
    }
}

/** States reported by `com.webos.service.tvpower/power/getPowerState`. */
object PowerStates {
    val screenOn = setOf("Active")
    val screenOff = setOf("Screen Off", "Screen Saver")
}

/** Live status (port of `StatusHub.state` plus what the web app derived from it). Immutable; update with copy. */
data class TVStatus(
    val configured: Boolean = false,
    val connected: Boolean = false,
    val paired: Boolean = false,
    /** The TV is showing its "Allow" prompt right now. */
    val awaitingAllow: Boolean = false,
    val power: TVPower? = null,
    val volume: Int? = null,
    val muted: Boolean? = null,
    val appID: String? = null,
    val appTitle: String? = null,
    /** Why the last connection attempt failed, or why the connection dropped. */
    val lastError: TVError? = null,
    /** The TV's MAC for the connection it's using. */
    val reportedMAC: String? = null,
    /** Every MAC the TV reported (wired and Wi-Fi), the active one first. */
    val reportedMACs: List<String> = emptyList(),
) {
    /** "The TV is off" is a normal state, not an error: no banner, controls explain it. */
    val tvIsOff: Boolean get() = !connected && power == TVPower.Off

    /** Volume subscription payload: nested `volumeStatus` (webOS 5+) or flat; mute under one of three names. */
    fun applyingVolume(payload: JsonElement): TVStatus {
        val status = payload["volumeStatus"] ?: payload
        val muteValue = status["muteStatus"] ?: status["muted"] ?: status["mute"]
        return copy(volume = status["volume"].intValue, muted = muteValue?.isTruthy)
    }

    fun applyingPower(payload: JsonElement): TVStatus {
        val state = payload["state"].stringValue
        return if (state.isNullOrEmpty()) this else copy(power = TVPower.fromWebOS(state))
    }
}

object Foreground {
    const val URI = "com.webos.applicationManager/getForegroundAppInfo"

    /** `extraInfo` lists every window in front, not just the app underneath the Home screen. */
    val payload get() = obj("extraInfo" to true)
    const val HOME_APP_ID = "com.webos.app.fullhome"

    /**
     * The app actually in front (port of `LGWebOSTV.foreground_from`). On webOS 5 the Home screen is a separate
     * window drawn over the running app; a HOME-type window means the Home screen is up.
     */
    fun appID(payload: JsonElement): String? {
        val windows = payload["foregroundAppInfo"].arrayValue
            ?: return payload["appId"].stringValue?.ifEmpty { null }
        for (window in windows) {
            if (window["windowType"].stringValue == "_WEBOS_WINDOW_TYPE_HOME") {
                return window["appId"].stringValue?.ifEmpty { null } ?: HOME_APP_ID
            }
        }
        return windows.firstNotNullOfOrNull { it["appId"].stringValue?.ifEmpty { null } }
    }
}

data class TVApp(
    val id: String,
    val title: String,
    /** CSS colour from the TV (`bgColor` or `iconColor`), e.g. "#1A1A1A". */
    val backgroundColor: String?,
    val isSystemApp: Boolean,
    val iconURL: String?,
) {
    companion object {
        /** Launch points in launcher order (port of `list_apps`). */
        fun list(payload: JsonElement): List<TVApp> =
            payload["launchPoints"].arrayValue.orEmpty().mapNotNull { point ->
                val id = point["id"].stringValue?.ifEmpty { null } ?: return@mapNotNull null
                TVApp(
                    id = id,
                    title = point["title"].stringValue?.ifEmpty { null } ?: id,
                    backgroundColor = point["bgColor"].stringValue?.ifEmpty { null } ?: point["iconColor"].stringValue,
                    isSystemApp = point["systemApp"].isTruthy,
                    iconURL = point["icon"].stringValue?.ifEmpty { null } ?: point["largeIcon"].stringValue,
                )
            }
    }
}

data class TVInput(
    val id: String,
    val label: String,
    val connected: Boolean,
    val appID: String?,
    val iconURL: String?,
) {
    companion object {
        /** External inputs (port of `list_inputs`). */
        fun list(payload: JsonElement): List<TVInput> =
            payload["devices"].arrayValue.orEmpty().mapNotNull { device ->
                val id = device["id"].stringValue?.ifEmpty { null } ?: return@mapNotNull null
                TVInput(
                    id = id,
                    label = device["label"].stringValue?.ifEmpty { null } ?: id,
                    connected = device["connected"].isTruthy,
                    appID = device["appId"].stringValue?.ifEmpty { null },
                    iconURL = device["icon"].stringValue,
                )
            }
    }
}
