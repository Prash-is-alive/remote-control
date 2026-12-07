package org.prashisalive.tvkit.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.net.InetAddress

/**
 * Run diagnosis → "Local media streaming": everything needed to play a phone file on the TV, without playing
 * anything: SSDP, the renderer's description, the formats it accepts, its current state, and a loopback test of
 * the phone's media server (HEAD, ranges and DLNA headers, as the TV uses them).
 */
object DlnaDiagnostics {
    /** Containers and codecs we may want later, checked against the TV's `Sink` list. */
    val CHECKED_TYPES = listOf(
        "video/mp4" to "MP4", "video/x-matroska" to "MKV", "video/avi" to "AVI", "video/x-msvideo" to "AVI (x-msvideo)",
        "video/quicktime" to "MOV", "video/webm" to "WebM", "video/mp2t" to "MPEG-TS", "video/mpeg" to "MPEG",
        "video/x-ms-wmv" to "WMV", "video/3gpp" to "3GP", "audio/mpeg" to "MP3", "audio/mp4" to "M4A/AAC",
        "audio/flac" to "FLAC", "audio/wav" to "WAV", "audio/x-ogg" to "OGG", "image/jpeg" to "JPEG", "image/png" to "PNG",
    )

    suspend fun run(
        tvHost: String,
        local: InetAddress?,
        session: CastSession?,
        clock: () -> Long = System::currentTimeMillis,
    ): List<String> {
        val out = mutableListOf<String>()
        fun since(start: Long) = "${clock() - start} ms"
        fun err(e: Throwable) = "${e.javaClass.simpleName}: ${e.message}"

        out += "TV host: $tvHost; phone address facing the TV: ${local?.hostAddress ?: "NONE (not on the TV's network?)"}"

        // SSDP
        var start = clock()
        val replies = mutableListOf<SsdpReply>()
        try {
            withTimeoutOrNull(4_000) { DlnaRenderer.search(timeoutMillis = 2_500).collect { replies += it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            out += "SSDP: FAILED ${err(e)}"
        }
        val fromTV = replies.filter { it.source == tvHost }
        out += "SSDP: ${replies.size} replies in ${since(start)}, ${fromTV.size} from the TV"
        fromTV.forEach { out += "  ${it.searchTarget} at ${it.location}; server ${it.server}" }
        replies.filter { it.source != tvHost }.map { it.source }.distinct().takeIf { it.isNotEmpty() }
            ?.let { out += "  other renderers: ${it.joinToString(", ")}" }

        // Description
        start = clock()
        var renderer: DlnaRenderer? = null
        for (location in fromTV.mapNotNull { it.location }.distinct()) {
            try {
                val description = DlnaRenderer.fetchDescription(location)
                if (description.avTransport != null) {
                    renderer = DlnaRenderer(description)
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                out += "Description $location: FAILED ${err(e)}"
            }
        }
        if (renderer == null) renderer = session?.knownRenderer()?.takeIf { it.description.host == tvHost }
        if (renderer == null) {
            out += "Renderer: NOT FOUND (no AVTransport from the TV). Streaming can't work until SSDP finds it."
            return out + sessionLog(session)
        }
        val d = renderer.description
        out += "Renderer: ${d.friendlyName}; ${d.manufacturer} ${d.modelName} ${d.modelNumber}; ${d.deviceType} (${since(start)})"
        out += "Description: ${d.location}"
        d.services.forEach { out += "  ${it.type.substringAfter(":service:")} → ${runCatching { java.net.URI(it.controlURL).path }.getOrDefault(it.controlURL)}" }

        // Formats
        start = clock()
        try {
            val info = renderer.protocolInfo()
            val sink = SinkFormat.parseList(info["Sink"])
            out += "Formats the TV accepts (GetProtocolInfo Sink): ${sink.size} entries in ${since(start)}"
            SinkFormat.summary(sink).forEach { out += "  $it" }
            val mimes = sink.map { it.mime.substringBefore(';') }.toSet()
            out += "Format check: " + CHECKED_TYPES.joinToString(", ") { (mime, label) -> "$label ${if (mime in mimes) "yes" else "no"}" }
            out += "Note: the Sink list names containers; codecs inside (HEVC, E-AC3, DTS…) only show when playing."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            out += "GetProtocolInfo: FAILED ${err(e)}"
        }

        // State
        try {
            val t = renderer.transportInfo()
            out += "Transport: ${t.state} (${t.status}), speed ${t.speed}; actions now: ${renderer.transportActions()}"
            val p = renderer.positionInfo()
            out += "Position: ${p.positionMillis?.let(DlnaTime::short)} / ${p.durationMillis?.let(DlnaTime::short)}; track ${p.trackURI?.ifEmpty { "none" }}"
            if (t.state.uppercase().contains("TRANSITIONING") && t.state.isNotEmpty()) {
                out += "  The TV's player is mid-transition: a new cast sends Stop first to clear it."
            }
            out += "Volume (RenderingControl): ${runCatching { renderer.volume() }.getOrNull() ?: "unknown"}"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            out += "Transport state: FAILED ${err(e)}"
        }

        // Server self-test
        out += serverSelfTest(local)
        return out + sessionLog(session)
    }

    /** Serves 1 MiB from the phone's own Wi-Fi address and reads it back the way the TV does. */
    suspend fun serverSelfTest(local: InetAddress?): List<String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        if (local == null) return@withContext listOf("Phone media server: skipped (no address facing the TV)")
        val bytes = ByteArray(1 shl 20) { (it % 251).toByte() }
        val served = mutableListOf<ServedRequest>()
        val server = MediaHttpServer(local) { synchronized(served) { served += it } }
        try {
            server.start()
            val url = server.url(local.hostAddress, server.register(ByteArrayMediaSource(bytes, "selftest.mp4")))
            val client = DlnaRenderer.defaultClient
            client.newCall(Request.Builder().url(url).head().build()).execute().use { r ->
                out += "Phone media server on ${local.hostAddress}:${server.port}: HEAD ${r.code}, length ${r.header("Content-Length")}, " +
                    "type ${r.header("Content-Type")}, ranges ${r.header("Accept-Ranges")}, dlna ${r.header("transferMode.dlna.org")}"
            }
            client.newCall(Request.Builder().url(url).header("Range", "bytes=1000-1999").build()).execute().use { r ->
                val body = r.body.bytes()
                val ok = r.code == 206 && body.contentEquals(bytes.copyOfRange(1000, 2000))
                out += "  Range 1000-1999: ${r.code} ${r.header("Content-Range")}, ${if (ok) "bytes match" else "WRONG BYTES"}"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            out += "Phone media server: FAILED ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            server.stop()
        }
        out
    }

    private fun sessionLog(session: CastSession?): List<String> {
        val log = session?.log().orEmpty()
        return listOf("Cast attempts (newest last):") + log.ifEmpty { listOf("  none since the app started") }
    }
}
