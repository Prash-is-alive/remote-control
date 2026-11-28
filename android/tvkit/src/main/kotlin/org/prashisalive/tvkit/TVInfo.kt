package org.prashisalive.tvkit

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * "About TV": everything the TV will say about itself, gathered from several APIs into labelled sections
 * (port of `TVInfo.swift` / `backend/services/tv_info.py`). Each source is optional: if one fails the others
 * still show, and the failure is listed in [errors].
 */
data class TVInfo(val sections: List<Section>, val errors: List<String>) {
    data class Section(val title: String, val items: List<Item>)
    data class Item(val label: String, val value: String)

    operator fun get(title: String): Map<String, String>? =
        sections.firstOrNull { it.title == title }?.items?.associate { it.label to it.value }

    companion object {
        private val soundOutputs = mapOf(
            "tv_speaker" to "TV speakers", "external_arc" to "HDMI ARC", "external_optical" to "Optical",
            "bt_soundbar" to "Bluetooth soundbar", "headphone" to "Headphones", "lineout" to "Line out",
            "tv_external_speaker" to "TV speakers + external",
        )
        private val panelMakers = mapOf(
            "LGD" to "LG Display", "SDC" to "Samsung Display", "BOE" to "BOE", "AUO" to "AU Optronics",
            "CSOT" to "CSOT", "INX" to "Innolux",
        )
        private val displayTypes = mapOf("LCD DISPLAY" to "LCD", "OLED DISPLAY" to "OLED")
        private val powerLabels = mapOf(
            "Active" to "On", "Screen Off" to "Screen off (sound on)", "Screen Saver" to "Screen saver",
            "Active Standby" to "Standby", "Suspend" to "Standby",
        )
        private val falsyFlags = setOf("", "off", "false", "none", "not support", "vrr_off")

        /**
         * Gathers everything. The first request has no safety net: if the TV is off it throws once instead of
         * listing every failed source.
         */
        suspend fun gather(
            request: suspend (uri: String, payload: JsonElement?) -> JsonElement,
            ip: String,
            mac: String?,
            appName: suspend (String) -> String?,
        ): TVInfo {
            val errors = mutableListOf<String>()
            val empty = JsonObject(emptyMap())

            suspend fun fetch(label: String, uri: String, payload: JsonElement? = null): JsonElement = try {
                request(uri, payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errors += "$label: ${TVError.from(e).message}"
                empty
            }

            suspend fun setting(category: String, key: String): JsonElement? =
                fetch(key, "settings/getSystemSettings", obj("category" to category, "keys" to listOf(key)))["settings"][key]

            val sw = request("com.webos.service.update/getCurrentSWInformation", null)
            val system = fetch("system info", "system/getSystemInfo")
            val cfg = fetch("hardware config", "config/getConfigs", obj("configNames" to listOf("tv.nyx.*", "tv.model.*")))["configs"] ?: empty
            val net = fetch("network", "com.webos.service.connectionmanager/getinfo")
            val inputs = fetch("inputs", "com.webos.service.eim/getAllInputStatus")["devices"].arrayValue.orEmpty()
            val volumeRaw = fetch("volume", "audio/getVolume")
            val volume = volumeRaw["volumeStatus"] ?: volumeRaw
            val sound = fetch("sound output", "audio/getSoundOutput")["soundOutput"]
            val power = fetch("power", SSAPConnection.POWER_STATE_URI)["state"]
            val appID = Foreground.appID(fetch("current app", Foreground.URI, Foreground.payload))
            val deviceName = setting("network", "deviceName")
            val backlight = setting("picture", "backlight")
            val onScreen = appID?.let { appName(it) }

            fun model(key: String) = cfg["tv.model.$key"]
            fun nyx(key: String) = cfg["tv.nyx.$key"]

            val wired = net["wiredInfo"]["macAddress"].stringValue
            val wifi = net["wifiInfo"]["macAddress"].stringValue
            val ownMAC = mac.orEmpty().lowercase()
            val connection = when {
                ownMAC.isNotEmpty() && ownMAC == wired.orEmpty().lowercase() -> "Ethernet (wired)"
                ownMAC.isNotEmpty() && ownMAC == wifi.orEmpty().lowercase() -> "Wi-Fi"
                else -> null
            }

            val inches = text(model("moduleInchType"))
            val display = text(model("displayType"))?.let { displayTypes[it] ?: it }
            val screen = inches?.let { "$it\" ${display.orEmpty()}".trim() } ?: display
            val maker = text(model("moduleMakerType"))
            val backlightType = text(model("moduleBackLightType"))
            val firmware = text(nyx("firmwareVersion"))
                ?: text(sw["major_ver"])?.let { "$it.${sw["minor_ver"].displayText ?: "None"}" }
            val level = volume["volume"]?.takeUnless { it.isNull }
            val muted = volume["muteStatus"].isTruthy
            val bootloader = text(nyx("bootloaderVersion"))?.split('/')?.firstOrNull()
            val wifiType = text(model("wifiType"))?.replace("WiFi_BT", "Wi-Fi + Bluetooth")

            val sections = listOfNotNull(
                section(
                    "Device",
                    "Brand" to text(model("TVBrandName")),
                    "Manufacturer" to text(model("TVManufacturer")),
                    "Model" to (text(system["modelName"]) ?: text(model("modelname"))),
                    "Screen" to screen,
                    "Panel" to joined(maker?.let { panelMakers[it] ?: it }, backlightType?.let { "$it-lit backlight" }),
                    "Serial number" to text(model("serialnumber")),
                    "Name on the network" to text(deviceName),
                ),
                section(
                    "Software",
                    "webOS" to text(sw["product_name"]),
                    "Firmware" to firmware,
                    "Platform version" to text(nyx("platformVersion")),
                    "Bootloader" to bootloader?.ifEmpty { null },
                    "OTA ID" to (text(nyx("otaId")) ?: text(sw["model_name"])),
                    "Region" to joined(text(sw["country"]), text(sw["language_code"])),
                    "Broadcast system" to (text(nyx("tvBroadcastSystem")) ?: text(system["receiverType"])),
                ),
                section(
                    "Picture & sound",
                    "HDR" to yesNo(model("supportHDR")),
                    "Dolby Vision" to yesNo(model("supportDolbyVisionHDR")),
                    "Variable refresh rate" to yesNo(model("supportVRR")),
                    "Local dimming" to yesNo(model("supportLocalDimming")),
                    "Speakers" to text(model("audioSpkWatt"))?.let { joined(it, text(model("soundModeType"))) },
                    "Headphone output" to yesNo(model("supportHeadPhone")),
                ),
                section(
                    "Network",
                    "IP address" to ip,
                    "Connected by" to connection,
                    "Wired MAC" to wired,
                    "Wi-Fi MAC" to wifi,
                    "Wireless" to wifiType?.ifEmpty { null },
                    "Wake-on-LAN" to yesNo(model("supportWol")),
                    "Quick Start+" to (if (model("instantBoot").stringValue == "quickStartPlus") "Supported" else null),
                    "USB ports" to text(model("maxInputNumberUsb")),
                ),
                section(
                    "Inputs",
                    *inputs.map { device ->
                        (text(device["label"]) ?: text(device["id"]) ?: "Input") to inputStatus(device, appID)
                    }.toTypedArray(),
                ),
                section(
                    "Right now",
                    "Power" to text(power)?.let { powerLabels[it] ?: it },
                    "On screen" to onScreen,
                    "Volume" to level?.let { "${it.displayText.orEmpty()}${if (muted) " (muted)" else ""}" },
                    "Sound output" to text(sound)?.let { soundOutputs[it] ?: it },
                    "Backlight" to text(backlight),
                ),
            )
            return TVInfo(sections, errors)
        }

        /** "On screen", "Plugged in" (with the device's HDMI-CEC name when the TV reports one) or "Empty". */
        fun inputStatus(device: JsonElement, appOnScreen: String?): String {
            val connected = device["connected"].isTruthy
            val label = text(device["label"])
            val name = listOf("deviceName", "spdProductName", "cecDeviceName", "connectedDeviceName")
                .firstNotNullOfOrNull { key -> text(device[key])?.takeIf { it != label } }
            val onScreen = appOnScreen != null && text(device["appId"]) == appOnScreen
            val status = if (onScreen) "On screen" else if (connected) "Plugged in" else "Empty"
            if (!(connected || onScreen) || name == null) return status
            return "$status · $name"
        }

        /** The value as text, or null when Python would have treated it as missing (None or ''). */
        fun text(value: JsonElement?): String? {
            val display = value.displayText?.takeIf { it.isNotEmpty() } ?: return null
            if (value is JsonPrimitive && !value.isString && value.booleanOrNull == false) return null
            return display
        }

        fun yesNo(value: JsonElement?): String? {
            if (value.isNull) return null
            if (value is JsonPrimitive && value.isString) return if (value.content.lowercase() in falsyFlags) "No" else "Yes"
            return if (value.isTruthy) "Yes" else "No"
        }

        fun joined(vararg parts: String?): String? =
            parts.filterNotNull().filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.joinToString(" · ")

        /** Drops rows whose value is unknown, and the whole section if nothing is left. */
        fun section(title: String, vararg items: Pair<String, String?>): Section? {
            val rows = items.mapNotNull { (label, value) -> value?.takeIf { it.isNotEmpty() }?.let { Item(label, it) } }
            return if (rows.isEmpty()) null else Section(title, rows)
        }
    }
}
