package org.prashisalive.tvkit.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.prashisalive.tvkit.OkHttpWebSocketConnector
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

data class TransportInfo(val state: String, val status: String?, val speed: String?)

data class PositionInfo(val durationMillis: Long?, val positionMillis: Long?, val trackURI: String?)

/** One SSDP answer: who replied, and where its description is. */
data class SsdpReply(val source: String, val location: String?, val searchTarget: String?, val server: String?)

/**
 * A DLNA media renderer (the TV's UPnP AVTransport, RenderingControl and ConnectionManager services) driven over
 * SOAP, the way BubbleUPnP and other "play to" apps do it: the phone serves the file over HTTP, hands the TV its URL
 * with `SetAVTransportURI`, and the TV pulls the bytes itself.
 */
class DlnaRenderer(val description: RendererDescription, private val http: OkHttpClient = defaultClient) {
    private val avt get() = description.avTransport ?: throw IOException("The TV has no AVTransport service")

    suspend fun setURI(url: String, metadata: String) =
        call(avt, "SetAVTransportURI", listOf("CurrentURI" to url, "CurrentURIMetaData" to metadata), 10_000)

    /** The TV often answers Play only once it has buffered, so this waits much longer than other actions. */
    suspend fun play(timeoutMillis: Long = 20_000) = call(avt, "Play", listOf("Speed" to "1"), timeoutMillis)

    suspend fun pause() = call(avt, "Pause", emptyList())

    suspend fun stop() = call(avt, "Stop", emptyList())

    suspend fun seek(millis: Long) = call(avt, "Seek", listOf("Unit" to "REL_TIME", "Target" to DlnaTime.format(millis)), 10_000)

    suspend fun transportInfo(timeoutMillis: Long = 4_000): TransportInfo {
        val out = call(avt, "GetTransportInfo", emptyList(), timeoutMillis)
        return TransportInfo(
            out["CurrentTransportState"].orEmpty(),
            out["CurrentTransportStatus"],
            out["CurrentSpeed"],
        )
    }

    suspend fun positionInfo(timeoutMillis: Long = 4_000): PositionInfo {
        val out = call(avt, "GetPositionInfo", emptyList(), timeoutMillis)
        return PositionInfo(DlnaTime.parse(out["TrackDuration"]), DlnaTime.parse(out["RelTime"]), out["TrackURI"])
    }

    suspend fun mediaInfo(): Map<String, String> = call(avt, "GetMediaInfo", emptyList())

    suspend fun transportActions(): String? = call(avt, "GetCurrentTransportActions", emptyList())["Actions"]

    /** ConnectionManager `GetProtocolInfo`: the `Sink` list is every format the TV says it can play. */
    suspend fun protocolInfo(): Map<String, String> {
        val cm = description.connectionManager ?: throw IOException("The TV has no ConnectionManager service")
        return call(cm, "GetProtocolInfo", emptyList(), 12_000, withInstance = false) // 5 s on the real TV while playing
    }

    suspend fun volume(): Int? {
        val rc = description.renderingControl ?: return null
        return call(rc, "GetVolume", listOf("Channel" to "Master"))["CurrentVolume"]?.toIntOrNull()
    }

    /** Runs a SOAP action and returns the response's arguments; throws [UpnpException] for a fault. */
    suspend fun call(
        service: UpnpService,
        action: String,
        arguments: List<Pair<String, String>>,
        timeoutMillis: Long = 6_000,
        withInstance: Boolean = true,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val args = (if (withInstance) listOf("InstanceID" to "0") else emptyList()) + arguments
        val body = envelope(service.type, action, args)
        val request = Request.Builder()
            .url(service.controlURL)
            .header("SOAPACTION", "\"${service.type}#$action\"")
            .header("User-Agent", USER_AGENT)
            // The TV drops idle keep-alive connections without notice; a reused one fails "unexpected end of stream".
            .header("Connection", "close")
            .post(body.toRequestBody(SOAP_TYPE))
            .build()
        val client = http.newBuilder().callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS).build()
        client.newCall(request).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw UpnpException.parse(action, response.code, text)
            parseResponse(action, text)
        }
    }

    companion object {
        const val USER_AGENT = "SmartRemote/1.0 UPnP/1.0 DLNADOC/1.50"
        private val SOAP_TYPE = "text/xml; charset=\"utf-8\"".toMediaType()

        val defaultClient: OkHttpClient by lazy {
            OkHttpWebSocketConnector.sharedClient.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }

        fun envelope(serviceType: String, action: String, arguments: List<Pair<String, String>>): String = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body><u:").append(action).append(" xmlns:u=\"").append(serviceType).append("\">")
            for ((name, value) in arguments) append('<').append(name).append('>').append(UpnpXml.escape(value)).append("</").append(name).append('>')
            append("</u:").append(action).append("></s:Body></s:Envelope>")
        }

        fun parseResponse(action: String, xml: String): Map<String, String> {
            val inner = UpnpXml.blocks(xml, "${action}Response").firstOrNull() ?: return emptyMap()
            return UpnpXml.children(inner)
        }

        // Finding the renderer

        const val AVTRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"

        /** Sends SSDP M-SEARCHes for [targets] and emits every answer once. */
        fun search(targets: List<String> = listOf(AVTRANSPORT, MEDIA_RENDERER), timeoutMillis: Long = 2_500): Flow<SsdpReply> = channelFlow {
            val socket = DatagramSocket()
            try {
                socket.soTimeout = 300
                val group = InetAddress.getByName("239.255.255.250")
                runInterruptible(Dispatchers.IO) {
                    repeat(2) {
                        for (target in targets) {
                            val message = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n\r\n".toByteArray()
                            socket.send(DatagramPacket(message, message.size, group, 1900))
                        }
                    }
                }
                val seen = HashSet<String>()
                val buffer = ByteArray(4096)
                withTimeoutOrNull(timeoutMillis) {
                    while (true) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        val got = runInterruptible(Dispatchers.IO) {
                            try {
                                socket.receive(packet)
                                true
                            } catch (_: SocketTimeoutException) {
                                false
                            }
                        }
                        if (!got) continue
                        val text = String(packet.data, 0, packet.length)
                        fun header(name: String) = text.lineSequence().firstOrNull { it.startsWith("$name:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.ifEmpty { null }
                        val reply = SsdpReply(packet.address.hostAddress ?: "?", header("LOCATION"), header("ST"), header("SERVER"))
                        if (seen.add("${reply.location}|${reply.searchTarget}")) send(reply)
                    }
                }
            } finally {
                socket.close()
            }
        }.flowOn(Dispatchers.IO)

        suspend fun fetchDescription(location: String, http: OkHttpClient = defaultClient): RendererDescription = withContext(Dispatchers.IO) {
            val request = Request.Builder().url(location).header("User-Agent", USER_AGENT).header("Connection", "close").build()
            http.newBuilder().callTimeout(4, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Description at $location: HTTP ${response.code}")
                RendererDescription.parse(response.body.string(), location)
            }
        }

        /**
         * Finds the AVTransport renderer at [host] over SSDP. A TV can announce several devices (webOS also has a
         * second-screen device), so every location from that host is read until one has AVTransport.
         */
        suspend fun find(host: String, timeoutMillis: Long = 2_500, log: (String) -> Unit = {}): DlnaRenderer? {
            val locations = LinkedHashSet<String>()
            try {
                search(timeoutMillis = timeoutMillis).collect { reply ->
                    val locationHost = reply.location?.let { runCatching { URI(it).host }.getOrNull() }
                    if ((reply.source == host || locationHost == host) && reply.location != null && locations.add(reply.location)) {
                        log("SSDP reply from ${reply.source}: ${reply.searchTarget} at ${reply.location}")
                    }
                }
            } catch (e: Exception) {
                log("SSDP failed: ${e.javaClass.simpleName}: ${e.message}")
            }
            for (location in locations) {
                try {
                    val description = fetchDescription(location)
                    if (description.avTransport != null) return DlnaRenderer(description)
                    log("$location has no AVTransport")
                } catch (e: Exception) {
                    log("Description $location failed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            return null
        }
    }
}
