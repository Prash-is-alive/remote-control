package org.prashisalive.tvkit

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of tests/test_youtube.py (via `LogicTests.swift`). */
class YouTubeTests {
    private val id = "dQw4w9WgXcQ"

    @Test fun `accepted forms`() {
        val forms = listOf(
            id,
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?v=$id&t=42s&list=PL123",
            "https://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&feature=share",
            "https://youtu.be/$id",
            "https://youtu.be/$id?si=abcdef&t=10",
            "youtu.be/$id",
            "www.youtube.com/watch?v=$id",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id",
            "Check this out! https://youtu.be/$id so good",
            "  $id  ",
        )
        for (text in forms) assertEquals(id, YouTubeLink.videoID(text), text)
    }

    @Test fun rejected() {
        val forms = listOf(
            "", "hello world", "https://www.youtube.com/", "https://www.youtube.com/@somechannel",
            "https://www.youtube.com/playlist?list=PL123", "https://vimeo.com/123456789",
            "https://example.com/watch?v=$id", "https://youtu.be/short",
        )
        for (text in forms) assertNull(YouTubeLink.videoID(text), text)
        assertNull(YouTubeLink.videoID(null))
    }

    @Test fun `the TV app gets a tv link as contentTarget`() {
        assertEquals(obj("contentTarget" to "https://www.youtube.com/tv?v=$id"), YouTubeLink.launchParams(id))
    }
}

/** Ports of tests/test_foreground.py. */
class ForegroundTests {
    private val browser = obj(
        "windowId" to "", "appId" to "com.webos.app.browser", "windowType" to "_WEBOS_WINDOW_TYPE_CARD",
        "params" to emptyMap<String, Any>(), "processId" to "4877", "windowGroup" to false,
    )
    private val home = obj(
        "windowId" to "", "appId" to "com.webos.app.fullhome", "windowType" to "_WEBOS_WINDOW_TYPE_HOME",
        "params" to emptyMap<String, Any>(), "processId" to "3852", "windowGroup" to false,
    )

    @Test fun `home over an app is home`() {
        assertEquals("com.webos.app.fullhome", Foreground.appID(obj("foregroundAppInfo" to listOf(browser, home), "returnValue" to true)))
    }

    @Test fun `app alone is the app`() {
        assertEquals("com.webos.app.browser", Foreground.appID(obj("foregroundAppInfo" to listOf(browser), "returnValue" to true)))
    }

    @Test fun `plain payload still works`() {
        assertEquals("netflix", Foreground.appID(obj("appId" to "netflix", "windowId" to "", "processId" to "")))
    }

    @Test fun `nothing in front`() {
        assertNull(Foreground.appID(obj("foregroundAppInfo" to emptyList<Any>())))
        assertNull(Foreground.appID(obj("appId" to "")))
    }

    @Test fun `home window without an appId still means home`() {
        assertEquals(Foreground.HOME_APP_ID, Foreground.appID(obj("foregroundAppInfo" to listOf(mapOf("windowType" to "_WEBOS_WINDOW_TYPE_HOME")))))
    }
}

class StatusTests {
    @Test fun `volume nested under volumeStatus (webOS 5+)`() {
        val s = TVStatus().applyingVolume(obj("volumeStatus" to mapOf("volume" to 11, "muteStatus" to true)))
        assertEquals(11, s.volume)
        assertEquals(true, s.muted)
    }

    @Test fun `flat volume with the other mute spellings`() {
        var s = TVStatus().applyingVolume(obj("volume" to 30, "muted" to false))
        assertEquals(30, s.volume)
        assertEquals(false, s.muted)
        s = s.applyingVolume(obj("volume" to 31, "mute" to 1))
        assertEquals(true, s.muted)
        s = s.applyingVolume(obj("volume" to 32))
        assertNull(s.muted)
    }

    @Test fun `power states map like the backend`() {
        val cases = listOf(
            "Active" to TVPower.On, "Screen Off" to TVPower.ScreenOff, "Screen Saver" to TVPower.On,
            "Active Standby" to TVPower.Off, "Suspend" to TVPower.Off, "Power Off" to TVPower.Off, "Something New" to TVPower.On,
        )
        for ((state, expected) in cases) assertEquals(expected, TVStatus().applyingPower(obj("state" to state)).power, state)
    }

    @Test fun `the TV counts as off only when disconnected and reported off`() {
        val s = TVStatus(power = TVPower.Off)
        assertTrue(s.tvIsOff)
        assertFalse(s.copy(connected = true).tvIsOff)
    }
}

class ListTests {
    @Test fun `launch points keep launcher order and fall back sensibly`() {
        val apps = TVApp.list(
            obj(
                "launchPoints" to listOf(
                    mapOf("id" to "netflix", "title" to "Netflix", "icon" to "http://10.0.0.2:3000/resources/n.png", "bgColor" to "#000"),
                    mapOf("id" to "", "title" to "skipped"),
                    mapOf("id" to "noname", "largeIcon" to "https://10.0.0.2:3001/l.png", "iconColor" to "#fff", "systemApp" to true),
                ),
            ),
        )
        assertEquals(listOf("netflix", "noname"), apps.map { it.id })
        assertEquals("noname", apps[1].title)
        assertEquals("#fff", apps[1].backgroundColor)
        assertTrue(apps[1].isSystemApp)
        assertEquals("https://10.0.0.2:3001/l.png", apps[1].iconURL)
    }

    @Test fun inputs() {
        val inputs = TVInput.list(
            obj("devices" to listOf(mapOf("id" to "HDMI_1", "label" to "HDMI 1", "connected" to true, "appId" to "com.webos.app.hdmi1"), mapOf("id" to "AV_1"))),
        )
        assertEquals(2, inputs.size)
        assertTrue(inputs[0].connected && inputs[0].appID == "com.webos.app.hdmi1")
        assertTrue(inputs[1].label == "AV_1" && !inputs[1].connected && inputs[1].appID == null)
    }
}

class KeyboardTests {
    @Test fun `edits keep the common prefix`() {
        val cases = listOf(
            listOf("", "abc", 0, "abc"),
            listOf("abc", "abd", 1, "d"),
            listOf("hello", "help", 2, "p"),
            listOf("abc", "", 3, ""),
            listOf("same", "same", 0, ""),
            listOf("café", "cafe", 1, "e"),
            listOf("👍🏽", "👍", 1, ""), // two code points, like JS [...str]
        )
        for ((old, new, delete, insert) in cases) {
            assertEquals(KeyboardEdit(delete as Int, insert as String), KeyboardEdit.between(old as String, new as String), "$old -> $new")
        }
    }
}

class WakeOnLANTests {
    @Test fun `magic packet is 6 x FF then the MAC 16 times`() {
        val packet = WakeOnLAN.packet("ac:5a:f0:44:40:48")
        assertEquals(102, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        val mac = listOf(0xAC, 0x5A, 0xF0, 0x44, 0x40, 0x48).map { it.toByte() }
        for (i in 0 until 16) assertEquals(mac, packet.slice(6 + i * 6 until 12 + i * 6))
    }

    @Test fun `MAC formats`() {
        for (mac in listOf("ac:5a:f0:44:40:48", "AC-5A-F0-44-40-48", "ac5af0444048", "ac5a.f044.4048", " AC:5A:F0:44:40:48 ")) {
            assertEquals(listOf(0xAC, 0x5A, 0xF0, 0x44, 0x40, 0x48).map { it.toByte() }, WakeOnLAN.macBytes(mac).toList(), mac)
            assertEquals("ac:5a:f0:44:40:48", WakeOnLAN.normalizedMAC(mac))
        }
    }

    @Test fun `invalid MACs are refused`() {
        for (mac in listOf("", "zz:5a:f0:44:40:48", "ac:5a:f0:44:40", "ac:5a:f0:44:40:48:00")) {
            assertEquals(TVError.InvalidMACAddress(mac), assertFailsWith<TVError> { WakeOnLAN.packet(mac) })
        }
    }

    @Test fun `directed broadcast uses the real netmask`() {
        assertEquals("192.168.1.255", WakeOnLAN.directedBroadcast("192.168.1.106", "255.255.255.0"))
        assertEquals("10.1.255.255", WakeOnLAN.directedBroadcast("10.1.2.3", "255.255.0.0"))
        assertEquals("172.16.7.255", WakeOnLAN.directedBroadcast("172.16.5.9", "255.255.252.0"))
        assertNull(WakeOnLAN.directedBroadcast("nope", "255.255.255.0"))
    }

    @Test fun `prefix lengths become netmasks`() {
        assertEquals("255.255.255.0", WakeOnLAN.dotted(WakeOnLAN.prefixToMask(24)))
        assertEquals("255.255.252.0", WakeOnLAN.dotted(WakeOnLAN.prefixToMask(22)))
        assertEquals("0.0.0.0", WakeOnLAN.dotted(WakeOnLAN.prefixToMask(0)))
    }

    @Test fun `the report tells unicast and broadcast apart`() {
        val report = WakeReport(
            listOf(
                WakeReport.Attempt("10.0.0.2", 9, isBroadcast = false, error = null),
                WakeReport.Attempt("255.255.255.255", 9, isBroadcast = true, error = "No route to host"),
            ),
        )
        assertTrue(report.unicastSent)
        assertFalse(report.broadcastSent)
    }

    @Test fun `sending to loopback works`() {
        val report = UDPWakeOnLANSender().wake("aa:bb:cc:dd:ee:ff", "127.0.0.1")
        assertTrue(report.unicastSent)
        assertTrue(report.attempts.any { it.destination == "255.255.255.255" })
    }
}

/** Times are epoch milliseconds. The Swift Codable round-trip has no counterpart: the app stores the two fields itself. */
class SleepTimerTests {
    private val now = 1_000_000_000L

    @Test fun `counts down and fires once due`() {
        val timer = SleepTimer.starting(30, SleepTimer.Mode.InApp, now)
        assertEquals(1_800_000, timer.remainingMillis(now))
        assertEquals(SleepTimer.Due.NotYet, timer.check(now + 1_799_000))
        assertEquals(SleepTimer.Due.TurnOff, timer.check(now + 1_800_000))
    }

    @Test fun `a deadline missed long ago is dropped, not acted on`() {
        val timer = SleepTimer.starting(15, SleepTimer.Mode.InApp, now)
        assertEquals(SleepTimer.Due.TurnOff, timer.check(now + 900_000 + SleepTimer.LATE_GRACE_MILLIS))
        assertEquals(SleepTimer.Due.Expired, timer.check(now + 900_000 + SleepTimer.LATE_GRACE_MILLIS + 1))
    }

    @Test fun `a TV-side timer is left to the TV`() {
        assertEquals(SleepTimer.Due.HandledByTV, SleepTimer.starting(15, SleepTimer.Mode.OnTV, now).check(now + 901_000))
    }

    @Test fun `capped at 12 hours like the backend`() {
        assertEquals(12 * 3_600_000L, SleepTimer.starting(10_000, SleepTimer.Mode.InApp, now).remainingMillis(now))
    }

    @Test fun `formats like the web app`() {
        val cases = listOf(60_000L to "1 min", 61_000L to "2 min", 2_700_000L to "45 min", 3_600_000L to "1 h", 5_400_000L to "1 h 30 min", 7_200_000L to "2 h")
        for ((millis, text) in cases) assertEquals(text, SleepTimer.format(millis))
    }
}

/** Ports of tests/test_tv_info.py. */
class TVInfoTests {
    private val settings = mapOf<String, Any>("deviceName" to "webOS TV VS43UWA2A", "backlight" to 85)
    private val responses: Map<String, JsonElement> = mapOf(
        "com.webos.service.update/getCurrentSWInformation" to obj(
            "product_name" to "webOSTV 5.0", "major_ver" to "04", "minor_ver" to "60.95", "country" to "IN", "language_code" to "en-IN",
        ),
        "system/getSystemInfo" to obj("modelName" to "VS43UWA2A", "receiverType" to "DVB"),
        "config/getConfigs" to obj(
            "configs" to mapOf(
                "tv.nyx.firmwareVersion" to "04.60.95", "tv.nyx.platformVersion" to "5.6.0",
                "tv.nyx.bootloaderVersion" to "6.00.140/6.00.140",
                "tv.model.TVBrandName" to "VISE", "tv.model.moduleInchType" to "43", "tv.model.displayType" to "LCD DISPLAY",
                "tv.model.moduleMakerType" to "LGD", "tv.model.supportHDR" to true, "tv.model.supportVRR" to "vrr_off",
                "tv.model.audioSpkWatt" to "10W", "tv.model.serialnumber" to "ABC123",
            ),
        ),
        "com.webos.service.connectionmanager/getinfo" to obj(
            "wiredInfo" to mapOf("macAddress" to "AC:5A:F0:44:40:48"), "wifiInfo" to mapOf("macAddress" to "54:77:87:B0:A0:4E"),
        ),
        "com.webos.service.eim/getAllInputStatus" to obj(
            "devices" to listOf(mapOf("id" to "AV_1", "label" to "AV", "connected" to true), mapOf("id" to "HDMI_1", "label" to "HDMI 1", "connected" to false)),
        ),
        "audio/getVolume" to obj("volumeStatus" to mapOf("volume" to 11, "muteStatus" to true)),
        "audio/getSoundOutput" to obj("soundOutput" to "tv_speaker"),
        "com.webos.service.tvpower/power/getPowerState" to obj("state" to "Active"),
        "com.webos.applicationManager/getForegroundAppInfo" to obj(
            "foregroundAppInfo" to listOf(mapOf("appId" to "netflix", "windowType" to "_WEBOS_WINDOW_TYPE_CARD")),
        ),
    )

    private suspend fun gather(
        failing: Set<String> = emptySet(),
        overrides: Map<String, JsonElement> = emptyMap(),
        names: Map<String, String> = mapOf("netflix" to "Netflix"),
    ): TVInfo = TVInfo.gather(
        request = { uri, payload ->
            if (uri in failing) throw TVError.TV("404 no such service or method")
            if (uri == "settings/getSystemSettings") {
                val key = payload["keys"][0].stringValue.orEmpty()
                obj("settings" to mapOf(key to (settings[key] ?: JsonNull)))
            } else {
                overrides[uri] ?: responses[uri] ?: obj()
            }
        },
        ip = "192.168.1.106", mac = "ac:5a:f0:44:40:48", appName = { names[it] },
    )

    @Test fun `sections and formatting`() = runTest {
        val info = gather()
        assertEquals("VISE", info["Device"]?.get("Brand"))
        assertEquals("43\" LCD", info["Device"]?.get("Screen"))
        assertTrue(info["Device"]?.get("Panel")?.startsWith("LG Display") == true)
        assertEquals("04.60.95", info["Software"]?.get("Firmware"))
        assertEquals("6.00.140", info["Software"]?.get("Bootloader"))
        assertEquals("Yes", info["Picture & sound"]?.get("HDR"))
        assertEquals("No", info["Picture & sound"]?.get("Variable refresh rate"))
        assertEquals("Ethernet (wired)", info["Network"]?.get("Connected by"))
        assertEquals(mapOf("AV" to "Plugged in", "HDMI 1" to "Empty"), info["Inputs"])
        assertEquals("11 (muted)", info["Right now"]?.get("Volume"))
        assertEquals("Netflix", info["Right now"]?.get("On screen"))
        assertEquals("TV speakers", info["Right now"]?.get("Sound output"))
        assertEquals("85", info["Right now"]?.get("Backlight"))
        assertEquals("webOS TV VS43UWA2A", info["Device"]?.get("Name on the network"))
        assertEquals(listOf("Device", "Software", "Picture & sound", "Network", "Inputs", "Right now"), info.sections.map { it.title })
    }

    @Test fun `input labels - on screen, plugged in with its CEC name, empty`() {
        assertEquals(
            "On screen",
            TVInfo.inputStatus(obj("id" to "HDMI_1", "label" to "HDMI 1", "connected" to true, "appId" to "com.webos.app.hdmi1"), "com.webos.app.hdmi1"),
        )
        assertEquals(
            "Plugged in · PlayStation 4",
            TVInfo.inputStatus(obj("id" to "HDMI_2", "label" to "HDMI 2", "connected" to true, "deviceName" to "PlayStation 4"), "netflix"),
        )
        assertEquals("Empty", TVInfo.inputStatus(obj("id" to "HDMI_3", "label" to "HDMI 3", "connected" to false, "deviceName" to "Old box"), null))
        assertEquals("Plugged in", TVInfo.inputStatus(obj("id" to "AV_1", "label" to "AV", "connected" to true, "deviceName" to "AV"), null))
    }

    @Test fun `home screen over an app`() = runTest {
        val info = gather(
            overrides = mapOf(
                "com.webos.applicationManager/getForegroundAppInfo" to obj(
                    "foregroundAppInfo" to listOf(
                        mapOf("appId" to "com.webos.app.browser", "windowType" to "_WEBOS_WINDOW_TYPE_CARD"),
                        mapOf("appId" to "com.webos.app.fullhome", "windowType" to "_WEBOS_WINDOW_TYPE_HOME"),
                    ),
                ),
            ),
            names = mapOf("com.webos.app.fullhome" to "Home screen"),
        )
        assertEquals("Home screen", info["Right now"]?.get("On screen"))
    }

    @Test fun `one failing source keeps the rest`() = runTest {
        val info = gather(failing = setOf("com.webos.service.eim/getAllInputStatus"))
        assertNull(info["Inputs"])
        assertNotNull(info["Device"])
        assertEquals(1, info.errors.size)
        assertTrue("inputs" in info.errors.first())
    }

    @Test fun `TV off raises once`() = runTest {
        val result = runCatching { gather(failing = setOf("com.webos.service.update/getCurrentSWInformation")) }
        assertTrue(result.exceptionOrNull() is TVError)
    }
}

class DiscoveryTests {
    @Test fun `a 24-bit subnet scans 253 hosts, not the phone itself`() {
        val hosts = TVDiscovery.subnetHosts("192.168.1.102", "255.255.255.0")
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertTrue("192.168.1.106" in hosts)
        assertFalse("192.168.1.102" in hosts)
    }

    @Test fun `a 22-bit subnet is scanned, anything bigger or link-local is not`() {
        assertEquals(1021, TVDiscovery.subnetHosts("10.0.1.5", "255.255.252.0").size)
        assertTrue(TVDiscovery.subnetHosts("10.0.1.5", "255.255.0.0").isEmpty())
        assertTrue(TVDiscovery.subnetHosts("169.254.3.4", "255.255.0.0").isEmpty())
        assertTrue(TVDiscovery.subnetHosts("nope", "255.255.255.0").isEmpty())
    }

    @Test fun `the TV's UPnP description gives its name and model`() {
        val xml = """
            <?xml version="1.0"?><root><device><deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
            <friendlyName>webOS TV VS43UWA2A</friendlyName><manufacturer>LG Electronics</manufacturer>
            <modelName>LG Smart TV</modelName><modelNumber>VS43UWA2A</modelNumber></device></root>
        """.trimIndent()
        assertEquals("webOS TV VS43UWA2A" to "VS43UWA2A", TVDiscovery.parseDescription(xml))
        assertNull(TVDiscovery.parseDescription("<root></root>"))
    }

    @Test fun `SSDP replies give the TV's description URL`() {
        val reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: http://192.168.1.106:1576/\r\nST: ${TVDiscovery.SSDP_SEARCH_TARGET}\r\n\r\n"
        assertEquals("http://192.168.1.106:1576/", TVDiscovery.parseSSDPLocation(reply))
        assertNull(TVDiscovery.parseSSDPLocation("HTTP/1.1 200 OK\r\n\r\n"))
    }

    @Test fun `the probe the scan is built on tells a listener from nothing`() = runTest {
        ServerSocket(0).use { server ->
            assertTrue(TVDiscovery.isReachable("127.0.0.1", server.localPort, 1_000))
        }
        // Port 1 (tcpmux) has no listener.
        assertFalse(TVDiscovery.isReachable("127.0.0.1", 1, 1_000))
    }
}

class TVURLTests {
    @Test fun `icon URLs without a port get the TV's port`() {
        // What the user's TV (webOS, VS43UWA2A) handed out.
        assertEquals(
            "https://192.168.1.106:3001/resources/d69ec1e971ce6a51a1a039dc6fa3f993b3cc1f07/SMALL_APP_ICON.png",
            fillingMissingPort("https://192.168.1.106/resources/d69ec1e971ce6a51a1a039dc6fa3f993b3cc1f07/SMALL_APP_ICON.png", 3001, true),
        )
        assertEquals("http://10.0.0.2:3000/a.png", fillingMissingPort("http://10.0.0.2/a.png", 3001, true))
        assertEquals("http://10.0.0.2:3000/a.png", fillingMissingPort("http://10.0.0.2:3000/a.png", 3001))
        assertEquals("ftp://10.0.0.2/a", fillingMissingPort("ftp://10.0.0.2/a"))
    }
}

class MACTests {
    private val wired = "ac:5a:f0:44:40:48"
    private val wifi = "54:77:87:b0:a0:4e"

    @Test fun `a connected state decides`() {
        assertEquals(listOf(wifi, wired), TVController.orderMACs(wired, wifi, "disconnected", "connected", null))
        assertEquals(listOf(wired, wifi), TVController.orderMACs(wired, wifi, "connected", null, null))
    }

    @Test fun `without states the firmware device_id decides`() {
        assertEquals(listOf(wired, wifi), TVController.orderMACs(wired, wifi, null, null, wired))
    }

    @Test fun `with nothing to go on, wired comes first`() {
        assertEquals(listOf(wired, wifi), TVController.orderMACs(wired, wifi, null, null, null))
        assertEquals(listOf(wifi), TVController.orderMACs(null, wifi, null, null, null))
        assertTrue(TVController.orderMACs(null, null, null, null, null).isEmpty())
    }
}
