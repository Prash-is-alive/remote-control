package org.prashisalive.tvkit.media

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Something the server can stream: a file on the phone, or bytes in a test. */
interface MediaSource {
    val title: String
    val mimeType: String
    /** Size in bytes; needed for `Range` requests (seeking). */
    val size: Long
    /** Duration from the file's metadata, when known; the TV is asked for its own. */
    val durationMillis: Long?
    /** A stream positioned at [offset]. */
    fun open(offset: Long): InputStream
}

class ByteArrayMediaSource(
    private val bytes: ByteArray,
    override val title: String = "test",
    override val mimeType: String = "video/mp4",
    override val durationMillis: Long? = null,
) : MediaSource {
    override val size: Long get() = bytes.size.toLong()
    override fun open(offset: Long): InputStream = bytes.inputStream().also { it.skip(offset) }
}

/** What the TV asked for and how much it got, for the diagnosis and the cast log. */
data class ServedRequest(
    val method: String,
    val path: String,
    val range: String?,
    val status: Int,
    val bytes: Long,
    val userAgent: String?,
    val outcome: String,
)

/**
 * A tiny HTTP/1.1 file server on the phone's Wi-Fi address that the TV pulls media from. It answers `HEAD` and
 * `GET` with `Range` (the TV seeks by asking for byte ranges), sends DLNA's `transferMode`/`contentFeatures`
 * headers, and serves only the registered files under unguessable paths. One thread per connection: the TV opens
 * a few at a time, and a paused TV just leaves its connection blocked on TCP back-pressure.
 */
class MediaHttpServer(
    private val bindAddress: InetAddress? = null,
    private val onRequest: (ServedRequest) -> Unit = {},
) {
    private var server: ServerSocket? = null
    private val sources = ConcurrentHashMap<String, MediaSource>()
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val random = SecureRandom()
    private val active = AtomicInteger()

    val port: Int get() = server?.localPort ?: -1
    val isRunning: Boolean get() = server?.isClosed == false
    val activeConnections: Int get() = active.get()

    @Synchronized
    fun start() {
        if (isRunning) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bindAddress, 0), 16)
        server = socket
        thread(name = "media-http-accept", isDaemon = true) { acceptLoop(socket) }
    }

    /** Registers [source] and returns its path (`/media/<token>/<name>.mp4`). */
    fun register(source: MediaSource): String {
        val token = ByteArray(12).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val extension = extensionFor(source.mimeType)
        val name = source.title.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').take(40).ifEmpty { "video" }
        val path = "/media/$token/$name.$extension"
        sources[path] = source
        return path
    }

    fun unregisterAll() = sources.clear()

    fun url(host: String, path: String) = "http://$host:$port$path"

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        open.forEach { runCatching { it.close() } }
        open.clear()
        sources.clear()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            open += client
            thread(name = "media-http-conn", isDaemon = true) {
                active.incrementAndGet()
                try {
                    client.use { handle(it) }
                } catch (_: Exception) {
                } finally {
                    active.decrementAndGet()
                    open -= client
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 30_000
        socket.tcpNoDelay = true
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream().buffered(64 * 1024)
        val requestLine = readLine(input) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0)?.uppercase().orEmpty()
        val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()
        val rangeHeader = headers["range"]
        val agent = headers["user-agent"]
        fun log(status: Int, bytes: Long, outcome: String) = onRequest(ServedRequest(method, path, rangeHeader, status, bytes, agent, outcome))

        val source = sources[path]
        if (method != "GET" && method != "HEAD") {
            writeHead(out, 405, "Method Not Allowed", mapOf("Allow" to "GET, HEAD", "Content-Length" to "0"))
            out.flush()
            log(405, 0, "method not allowed")
            return
        }
        if (source == null) {
            writeHead(out, 404, "Not Found", mapOf("Content-Length" to "0"))
            out.flush()
            log(404, 0, "unknown path")
            return
        }
        val size = source.size
        val range = parseRange(rangeHeader, size)
        val common = linkedMapOf(
            "Content-Type" to source.mimeType,
            "Accept-Ranges" to "bytes",
            "transferMode.dlna.org" to "Streaming",
            "contentFeatures.dlna.org" to Didl.contentFeatures(),
            "Cache-Control" to "no-cache",
            "Connection" to "close",
            "Server" to DlnaRenderer.USER_AGENT,
        )
        if (rangeHeader != null && range == null) {
            writeHead(out, 416, "Range Not Satisfiable", common + mapOf("Content-Range" to "bytes */$size", "Content-Length" to "0"))
            out.flush()
            log(416, 0, "bad range")
            return
        }
        val (start, end) = range ?: (0L to size - 1)
        val length = (end - start + 1).coerceAtLeast(0)
        val status = if (range != null) 206 else 200
        val headersOut = LinkedHashMap(common)
        headersOut["Content-Length"] = length.toString()
        if (range != null) headersOut["Content-Range"] = "bytes $start-$end/$size"
        writeHead(out, status, if (status == 206) "Partial Content" else "OK", headersOut)
        if (method == "HEAD") {
            out.flush()
            log(status, 0, "ok")
            return
        }
        val sent = longArrayOf(0)
        try {
            source.open(start).use { stream -> copy(stream, out, length, sent) }
            out.flush()
            log(status, sent[0], if (sent[0] == length) "complete" else "source ended early")
        } catch (e: SocketException) {
            log(status, sent[0], "TV closed the connection")
        } catch (e: IOException) {
            log(status, sent[0], "failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Copies up to [length] bytes, counting into [sent] as it goes so a dropped connection still reports progress. */
    private fun copy(input: InputStream, out: OutputStream, length: Long, sent: LongArray) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
            sent[0] += read
        }
    }

    private fun writeHead(out: OutputStream, status: Int, reason: String, headers: Map<String, String>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            for ((name, value) in headers) append(name).append(": ").append(value).append("\r\n")
            append("\r\n")
        }
        out.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private fun readLine(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.ISO_8859_1)
            if (b == '\n'.code) break
            if (b != '\r'.code) bytes.write(b)
            if (bytes.size() > 8192) return null
        }
        return bytes.toString(Charsets.ISO_8859_1)
    }

    companion object {
        /** `bytes=a-b`, `bytes=a-` or `bytes=-n` → inclusive (start, end); null when absent or unsatisfiable. */
        fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
            val spec = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) }?.substring(6)?.substringBefore(',')?.trim()
                ?: return null
            if (size <= 0) return null
            val dash = spec.indexOf('-').takeIf { it >= 0 } ?: return null
            val first = spec.substring(0, dash).trim()
            val last = spec.substring(dash + 1).trim()
            return if (first.isEmpty()) {
                val suffix = last.toLongOrNull()?.takeIf { it > 0 } ?: return null
                (size - minOf(suffix, size)) to size - 1
            } else {
                val start = first.toLongOrNull() ?: return null
                if (start >= size) return null
                val end = if (last.isEmpty()) size - 1 else (last.toLongOrNull() ?: return null).coerceAtMost(size - 1)
                if (end < start) null else start to end
            }
        }

        fun extensionFor(mime: String) = when (mime.lowercase()) {
            "video/mp4" -> "mp4"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-msvideo", "video/avi" -> "avi"
            "video/mp2t" -> "ts"
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            else -> "bin"
        }
    }
}
