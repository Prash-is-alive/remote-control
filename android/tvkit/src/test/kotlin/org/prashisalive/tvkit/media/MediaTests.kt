package org.prashisalive.tvkit.media

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real TV's MediaRenderer description (LG webOS 5, 2020), trimmed. */
private const val LG_DESCRIPTION = """<?xml version="1.0" encoding="UTF-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>webOS TV VS43UWA2A</friendlyName>
    <manufacturer>LG Electronics.</manufacturer>
    <modelName>LG TV</modelName>
    <modelNumber>1.0</modelNumber>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <controlURL>/AVTransport/6c1f/control.xml</controlURL>
        <eventSubURL>/AVTransport/6c1f/event.xml</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <controlURL>/ConnectionManager/6c1f/control.xml</controlURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <controlURL>/RenderingControl/6c1f/control.xml</controlURL>
      </service>
    </serviceList>
  </device>
</root>"""

class UpnpParsingTests {
    @Test fun parsesTheLGDescription() {
        val d = RendererDescription.parse(LG_DESCRIPTION, "http://192.168.1.106:1550/")
        assertEquals("webOS TV VS43UWA2A", d.friendlyName)
        assertEquals("http://192.168.1.106:1550/AVTransport/6c1f/control.xml", d.avTransport?.controlURL)
        assertEquals("http://192.168.1.106:1550/ConnectionManager/6c1f/control.xml", d.connectionManager?.controlURL)
        assertNotNull(d.renderingControl)
        assertEquals("192.168.1.106", d.host)
    }

    @Test fun parsesSoapResponsesAndFaults() {
        val ok = """<s:Envelope><s:Body><u:GetPositionInfoResponse xmlns:u="x"><Track>1</Track><TrackDuration>0:01:30</TrackDuration>""" +
            """<TrackURI>http://a/b?x=1&amp;y=2</TrackURI><RelTime>00:00:42</RelTime><AbsTime>NOT_IMPLEMENTED</AbsTime><Empty/></u:GetPositionInfoResponse></s:Body></s:Envelope>"""
        val args = DlnaRenderer.parseResponse("GetPositionInfo", ok)
        assertEquals("http://a/b?x=1&y=2", args["TrackURI"])
        assertEquals(90_000, DlnaTime.parse(args["TrackDuration"]))
        assertEquals(42_000, DlnaTime.parse(args["RelTime"]))
        assertNull(DlnaTime.parse(args["AbsTime"]))
        assertEquals("", args["Empty"])

        val fault = """<s:Envelope><s:Body><s:Fault><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
        val e = UpnpException.parse("SetAVTransportURI", 500, fault)
        assertEquals(701, e.code)
        assertTrue(e.isTransitionNotAvailable)
    }

    @Test fun timesAndEnvelope() {
        assertEquals("2:42:31", DlnaTime.format(9_751_708))
        assertEquals("0:00:05", DlnaTime.format(5_400))
        assertEquals("1:02:03", DlnaTime.short(3_723_000))
        assertEquals("2:03", DlnaTime.short(123_000))
        assertEquals(3_723_500, DlnaTime.parse("01:02:03.500"))
        val env = DlnaRenderer.envelope("urn:schemas-upnp-org:service:AVTransport:1", "Seek", listOf("InstanceID" to "0", "Target" to "<&>"))
        assertTrue("<u:Seek xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID><Target>&lt;&amp;&gt;</Target></u:Seek>" in env)
    }

    @Test fun didlIsEscapedAndComplete() {
        val didl = Didl.item("Tom & Jerry <1>", "http://p:1/media/t/a.mp4", "video/mp4", 1234, 61_000)
        assertTrue("<dc:title>Tom &amp; Jerry &lt;1&gt;</dc:title>" in didl)
        assertTrue("protocolInfo=\"http-get:*:video/mp4:DLNA.ORG_OP=01;" in didl)
        assertTrue("size=\"1234\"" in didl && "duration=\"0:01:01.000\"" in didl)
        assertTrue("<upnp:class>object.item.videoItem</upnp:class>" in didl)
    }

    @Test fun sinkList() {
        val sink = "http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_BL_CIF15_AAC_520;DLNA.ORG_OP=01,http-get:*:video/mp4:*," +
            "http-get:*:video/x-matroska:*,http-get:*:audio/L16;rate=44100;channels=2:DLNA.ORG_PN=LPCM"
        val list = SinkFormat.parseList(sink)
        assertEquals(4, list.size)
        assertEquals("AVC_MP4_BL_CIF15_AAC_520", list[0].profile)
        assertEquals(listOf("audio/l16;rate=44100;channels=2: LPCM", "video/mp4: AVC_MP4_BL_CIF15_AAC_520", "video/x-matroska"), SinkFormat.summary(list))
    }

    @Test fun ranges() {
        assertEquals(0L to 99L, MediaHttpServer.parseRange("bytes=0-", 100))
        assertEquals(10L to 19L, MediaHttpServer.parseRange("bytes=10-19", 100))
        assertEquals(90L to 99L, MediaHttpServer.parseRange("bytes=-10", 100))
        assertEquals(50L to 99L, MediaHttpServer.parseRange("bytes=50-500", 100))
        assertNull(MediaHttpServer.parseRange("bytes=100-", 100))
        assertNull(MediaHttpServer.parseRange("bytes=20-10", 100))
        assertNull(MediaHttpServer.parseRange(null, 100))
        // Files bigger than 2 GiB (the 16 GB 4K file from the real TV run).
        assertEquals(16_000_000_000L to 16_360_853_136L, MediaHttpServer.parseRange("bytes=16000000000-", 16_360_853_137L))
    }
}

class MediaHttpServerTests {
    private val client = OkHttpClient()
    private val bytes = ByteArray(300_000) { (it * 7 % 256).toByte() }

    @Test fun servesHeadRangesAndDlnaHeaders() {
        val requests = CopyOnWriteArrayList<ServedRequest>()
        val server = MediaHttpServer(InetAddress.getLoopbackAddress()) { requests += it }
        server.start()
        try {
            val path = server.register(ByteArrayMediaSource(bytes, "My clip.mp4"))
            assertTrue(path.endsWith("/My_clip.mp4"), path)
            val url = server.url("127.0.0.1", path)

            client.newCall(Request.Builder().url(url).head().build()).execute().use { r ->
                assertEquals(200, r.code)
                assertEquals("300000", r.header("Content-Length"))
                assertEquals("bytes", r.header("Accept-Ranges"))
                assertEquals("Streaming", r.header("transferMode.dlna.org"))
                assertEquals("video/mp4", r.header("Content-Type"))
            }
            client.newCall(Request.Builder().url(url).header("Range", "bytes=1000-").build()).execute().use { r ->
                assertEquals(206, r.code)
                assertEquals("bytes 1000-299999/300000", r.header("Content-Range"))
                assertContentEquals(bytes.copyOfRange(1000, bytes.size), r.body.bytes())
            }
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                assertEquals(200, r.code)
                assertContentEquals(bytes, r.body.bytes())
            }
            client.newCall(Request.Builder().url(url).header("Range", "bytes=999999-").build()).execute().use { assertEquals(416, it.code) }
            client.newCall(Request.Builder().url(server.url("127.0.0.1", "/media/nope/x.mp4")).build()).execute().use { assertEquals(404, it.code) }
            Thread.sleep(100)
            assertTrue(requests.any { it.status == 206 && it.bytes == 299_000L && it.outcome == "complete" })
        } finally {
            server.stop()
        }
    }
}

/**
 * A pretend LG renderer over real HTTP: starts stuck in LG_TRANSITIONING with an old URL (as the real TV was),
 * answers SetAVTransportURI with 701 until it gets a Stop, plays, pauses, seeks and reports its position.
 */
private class FakeRenderer {
    @Volatile var state = "LG_TRANSITIONING"
    @Volatile var uri = "http://192.168.1.100:42557/old/welcome.mp4"
    @Volatile var position = 0L
    val actions = CopyOnWriteArrayList<String>()
    private val http: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val location get() = "http://127.0.0.1:${http.address.port}/"

    init {
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val body = if (path == "/") {
                LG_DESCRIPTION
            } else {
                val request = ex.requestBody.readBytes().decodeToString()
                val action = ex.requestHeaders.getFirst("SOAPACTION").substringAfter('#').trim('"')
                actions += action
                val args = UpnpXml.children(UpnpXml.blocks(request, action).first())
                var fault = false
                val reply = when (action) {
                    "Stop" -> { state = "STOPPED"; "" }
                    "SetAVTransportURI" -> if (state.endsWith("TRANSITIONING")) { fault = true; "" } else { uri = args.getValue("CurrentURI"); "" }
                    "Play" -> { state = "PLAYING"; "" }
                    "Pause" -> { state = "PAUSED_PLAYBACK"; "" }
                    "Seek" -> { position = DlnaTime.parse(args["Target"])!!; "" }
                    "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
                    "GetPositionInfo" -> "<TrackDuration>0:10:00</TrackDuration><TrackURI>${UpnpXml.escape(uri)}</TrackURI><RelTime>${DlnaTime.format(position)}</RelTime>"
                    else -> ""
                }
                if (fault) {
                    ex.sendResponseHeaders(500, 0)
                    ex.responseBody.use { it.write("<s:Envelope><s:Body><s:Fault><detail><UPnPError><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>".toByteArray()) }
                    return@createContext
                }
                "<s:Envelope><s:Body><u:${action}Response xmlns:u=\"x\">$reply</u:${action}Response></s:Body></s:Envelope>"
            }
            val data = body.toByteArray()
            ex.sendResponseHeaders(200, data.size.toLong())
            ex.responseBody.use { it.write(data) }
        }
        http.start()
    }

    fun close() = http.stop(0)
}

class CastSessionTests {
    @Test fun fullSessionAgainstAStuckLGRenderer() = runBlocking {
        val tv = FakeRenderer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = CastSession(
            scope,
            addresses = { InetAddress.getLoopbackAddress() },
            finder = { _, _ -> DlnaRenderer(DlnaRenderer.fetchDescription(tv.location)) },
            pollMillis = 50,
        )
        try {
            session.play("127.0.0.1", ByteArrayMediaSource(ByteArray(1000), "clip.mp4", durationMillis = 600_000))
            val playing = withTimeout(5_000) { session.state.first { it.phase == CastPhase.Playing } }
            assertEquals("webOS TV VS43UWA2A", playing.rendererName)
            assertEquals(600_000, playing.durationMillis)
            // Stop came first, so the TV accepted the new URL (no 701), and it is ours.
            assertEquals(listOf("Stop", "SetAVTransportURI", "Play"), tv.actions.filter { it != "GetTransportInfo" && it != "GetPositionInfo" }.take(3))
            assertTrue(tv.uri.startsWith("http://127.0.0.1:") && tv.uri.endsWith("/clip.mp4"))

            session.togglePause()
            withTimeout(5_000) { while (tv.state != "PAUSED_PLAYBACK") delay(20) }
            session.seekTo(125_000)
            assertEquals(125_000, session.state.value.positionMillis) // optimistic
            withTimeout(5_000) { while (tv.position != 125_000L) delay(20) }
            session.seekBy(-30_000)
            withTimeout(5_000) { while (tv.position != 95_000L) delay(20) }

            // Someone presses Stop on the TV remote: the session ends and closes the server.
            tv.state = "STOPPED"
            val stopped = withTimeout(5_000) { session.state.first { !it.phase.isActive } }
            assertEquals(CastPhase.Stopped, stopped.phase)
            assertTrue(session.log().any { "SetAVTransportURI OK" in it })
        } finally {
            session.close()
            scope.cancel()
            tv.close()
        }
    }

    @Test fun userStopTellsTheTVAndGoesIdle() = runBlocking {
        val tv = FakeRenderer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = CastSession(scope, { InetAddress.getLoopbackAddress() }, { _, _ -> DlnaRenderer(DlnaRenderer.fetchDescription(tv.location)) }, pollMillis = 50)
        try {
            session.play("127.0.0.1", ByteArrayMediaSource(ByteArray(10)))
            withTimeout(5_000) { session.state.first { it.phase == CastPhase.Playing } }
            session.stop()
            withTimeout(5_000) { session.state.first { it.phase == CastPhase.Idle } }
            assertEquals("STOPPED", tv.state)
        } finally {
            scope.cancel()
            tv.close()
        }
    }

    @Test fun noRendererFails() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = CastSession(scope, { InetAddress.getLoopbackAddress() }, { _, _ -> null })
        session.play("10.0.0.9", ByteArrayMediaSource(ByteArray(10)))
        val failed = withTimeout(5_000) { session.state.first { it.phase == CastPhase.Failed } }
        assertTrue(failed.message!!.contains("media player"))
        scope.cancel()
    }
}
