/// The LG webOS pairing ("register") message, copied from `backend/tv/handshake.py`
/// (which took it from the open-source aiowebostv library, Apache-2.0).
public enum Registration {
    static let signature =
        "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbm"
        + "ctY2VydCIsInNpZ25hdHVyZVZlcnNpb24iOjF9.hrVRgjCwXVvE2OOSpDZ58hR"
        + "+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5iDzNhMBWRy"
        + "aMOv5zWSrthlf7G128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4"
        + "RlL48eb3lLKqTt2xKHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4OO2A27Pq1n"
        + "50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlpuAx/ECMeIZYDh6RMqaFM"
        + "2DXzdKX9NmmyqzJ3o/0lkk/N97gfVRLW5hA29yeAwaCViZNCP8iC9aO0q9fQoj"
        + "oa7NQnAtw=="

    static let permissions: [String] = [
        "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE", "TEST_OPEN", "TEST_PROTECTED",
        "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING",
        "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV", "CONTROL_POWER", "CONTROL_TV_SCREEN",
        "READ_APP_STATUS", "READ_CURRENT_CHANNEL", "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE",
        "READ_RUNNING_APPS", "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST", "READ_POWER_STATE",
        "READ_COUNTRY_INFO", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_SETTINGS",
    ]

    static let signedPermissions: [String] = [
        "TEST_SECURE", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_LGE_SDX", "READ_NOTIFICATIONS", "SEARCH", "WRITE_SETTINGS", "WRITE_NOTIFICATION_ALERT",
        "CONTROL_POWER", "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "READ_UPDATE_INFO",
        "UPDATE_FROM_REMOTE_APP", "READ_LGE_TV_INPUT_EVENTS", "READ_TV_CURRENT_TIME",
    ]

    static let messageID = "register_0"

    /// The register message. `signed: false` is the fallback for TVs that reject the signed manifest:
    /// the signature goes, and the signed permissions are merged into the plain list (sorted, deduplicated),
    /// exactly like `SSAPConnection._registration_msg`.
    public static func message(clientKey: String?, signed: Bool) -> JSONValue {
        var manifest: [String: JSONValue] = [
            "appVersion": "1.1",
            "manifestVersion": 1,
        ]
        if signed {
            manifest["permissions"] = .array(permissions.map(JSONValue.string))
            manifest["signatures"] = [["signature": .string(signature), "signatureVersion": 1]]
            manifest["signed"] = [
                "appId": "com.lge.test",
                "created": "20140509",
                "localizedAppNames": [
                    "": "LG Remote App",
                    "ko-KR": "리모컨 앱",
                    "zxx-XX": "ЛГ Rэмotэ AПП",
                ],
                "localizedVendorNames": ["": "LG Electronics"],
                "permissions": .array(signedPermissions.map(JSONValue.string)),
                "serial": "2f930e2d2cfe083771f68e4fe7bb07",
                "vendorId": "com.lge",
            ]
        } else {
            let merged = Set(permissions).union(signedPermissions).sorted()
            manifest["permissions"] = .array(merged.map(JSONValue.string))
        }

        var payload: [String: JSONValue] = [
            "forcePairing": false,
            "manifest": .object(manifest),
            "pairingType": "PROMPT",
        ]
        if let clientKey {
            payload["client-key"] = .string(clientKey)
        }
        return ["type": "register", "id": .string(messageID), "payload": .object(payload)]
    }
}
