package org.prashisalive.tvkit

import kotlinx.serialization.json.JsonObject

/**
 * The LG webOS pairing ("register") message, copied from `backend/tv/handshake.py` (which took it from the
 * open-source aiowebostv library, Apache-2.0). Port of `Registration.swift`.
 */
object Registration {
    internal const val SIGNATURE =
        "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbm" +
            "ctY2VydCIsInNpZ25hdHVyZVZlcnNpb24iOjF9.hrVRgjCwXVvE2OOSpDZ58hR" +
            "+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5iDzNhMBWRy" +
            "aMOv5zWSrthlf7G128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4" +
            "RlL48eb3lLKqTt2xKHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4OO2A27Pq1n" +
            "50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlpuAx/ECMeIZYDh6RMqaFM" +
            "2DXzdKX9NmmyqzJ3o/0lkk/N97gfVRLW5hA29yeAwaCViZNCP8iC9aO0q9fQoj" +
            "oa7NQnAtw=="

    internal val permissions = listOf(
        "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE", "TEST_OPEN", "TEST_PROTECTED",
        "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING",
        "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV", "CONTROL_POWER", "CONTROL_TV_SCREEN",
        "READ_APP_STATUS", "READ_CURRENT_CHANNEL", "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE",
        "READ_RUNNING_APPS", "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST", "READ_POWER_STATE",
        "READ_COUNTRY_INFO", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_SETTINGS",
    )

    internal val signedPermissions = listOf(
        "TEST_SECURE", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_LGE_SDX", "READ_NOTIFICATIONS", "SEARCH", "WRITE_SETTINGS", "WRITE_NOTIFICATION_ALERT",
        "CONTROL_POWER", "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "READ_UPDATE_INFO",
        "UPDATE_FROM_REMOTE_APP", "READ_LGE_TV_INPUT_EVENTS", "READ_TV_CURRENT_TIME",
    )

    const val MESSAGE_ID = "register_0"

    /**
     * The register message. `signed = false` is the fallback for TVs that reject the signed manifest: the
     * signature goes, and the signed permissions are merged into the plain list (sorted, deduplicated).
     */
    fun message(clientKey: String?, signed: Boolean): JsonObject {
        val manifest = linkedMapOf<String, Any?>(
            "appVersion" to "1.1",
            "manifestVersion" to 1,
        )
        if (signed) {
            manifest["permissions"] = permissions
            manifest["signatures"] = listOf(mapOf("signature" to SIGNATURE, "signatureVersion" to 1))
            manifest["signed"] = mapOf(
                "appId" to "com.lge.test",
                "created" to "20140509",
                "localizedAppNames" to mapOf(
                    "" to "LG Remote App",
                    "ko-KR" to "리모컨 앱",
                    "zxx-XX" to "ЛГ Rэмotэ AПП",
                ),
                "localizedVendorNames" to mapOf("" to "LG Electronics"),
                "permissions" to signedPermissions,
                "serial" to "2f930e2d2cfe083771f68e4fe7bb07",
                "vendorId" to "com.lge",
            )
        } else {
            manifest["permissions"] = (permissions + signedPermissions).toSortedSet().toList()
        }
        val payload = linkedMapOf<String, Any?>(
            "forcePairing" to false,
            "manifest" to manifest,
            "pairingType" to "PROMPT",
        )
        if (clientKey != null) payload["client-key"] = clientKey
        return obj("type" to "register", "id" to MESSAGE_ID, "payload" to payload)
    }
}
