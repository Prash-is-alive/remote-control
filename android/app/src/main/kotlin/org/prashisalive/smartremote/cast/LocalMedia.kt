package org.prashisalive.smartremote.cast

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.prashisalive.tvkit.media.MediaSource
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** What we learned about a picked file: shown on the page and in the diagnosis. */
data class LocalVideo(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val size: Long,
    val durationMillis: Long?,
    val video: String?,
    val audio: List<String>,
    val width: Int?,
    val height: Int?,
) {
    /** "H.264 1920×1080 · AAC" */
    val codecLine: String
        get() = listOfNotNull(
            video?.let { v -> codecName(v) + (if (width != null && height != null) " ${width}×$height" else "") },
            audio.takeIf { it.isNotEmpty() }?.joinToString(", ") { codecName(it) },
        ).joinToString(" · ").ifEmpty { "Unknown codecs" }

    /**
     * Codecs this TV (webOS 5) is known to decode inside MP4. Anything else may load and then show no picture or
     * no sound, so the page warns before trying.
     */
    val compatibilityWarning: String?
        get() {
            val v = video?.lowercase()
            val a = audio.map { it.lowercase() }
            return when {
                v == null -> "No video track found in this file."
                v !in setOf("video/avc", "video/hevc", "video/mp4v-es", "video/x-vnd.on2.vp9", "video/av01") ->
                    "The TV may not decode ${codecName(v)} video."
                a.isNotEmpty() && a.none { it in setOf("audio/mp4a-latm", "audio/mpeg", "audio/ac3", "audio/eac3", "audio/opus") } ->
                    "The TV may not play ${a.joinToString { codecName(it) }} audio."
                else -> null
            }
        }

    fun describe() = "$name; $mimeType; $size bytes; duration ${durationMillis ?: "?"} ms; $codecLine; tracks video=$video audio=$audio"

    companion object {
        fun codecName(mime: String) = when (mime.lowercase()) {
            "video/avc" -> "H.264"
            "video/hevc" -> "HEVC"
            "video/mp4v-es" -> "MPEG-4"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/av01" -> "AV1"
            "video/dolby-vision" -> "Dolby Vision"
            "audio/mp4a-latm" -> "AAC"
            "audio/mpeg" -> "MP3"
            "audio/ac3" -> "AC-3"
            "audio/eac3" -> "E-AC-3"
            "audio/eac3-joc" -> "E-AC-3 Atmos"
            "audio/ac4" -> "AC-4"
            "audio/opus" -> "Opus"
            "audio/true-hd" -> "TrueHD"
            "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
            else -> mime.substringAfter('/')
        }

        /** Reads name, size, duration and tracks. Runs on a background thread. */
        fun inspect(context: Context, uri: Uri): LocalVideo {
            val resolver = context.contentResolver
            var name = uri.lastPathSegment ?: "video.mp4"
            var size = -1L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            if (size < 0) size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1
            if (size <= 0) throw IOException("Can't read the file's size")

            var duration: Long? = null
            var video: String? = null
            val audio = mutableListOf<String>()
            var width: Int? = null
            var height: Int? = null
            runCatching {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, uri, null)
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                        when {
                            mime.startsWith("video/") && video == null -> {
                                video = mime
                                width = format.intOrNull(MediaFormat.KEY_WIDTH)
                                height = format.intOrNull(MediaFormat.KEY_HEIGHT)
                            }
                            mime.startsWith("audio/") -> audio += mime
                        }
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            duration = maxOf(duration ?: 0, format.getLong(MediaFormat.KEY_DURATION) / 1000)
                        }
                    }
                } finally {
                    extractor.release()
                }
            }
            if (duration == null) {
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    } finally {
                        retriever.release()
                    }
                }
            }
            val mime = resolver.getType(uri)?.takeIf { it.startsWith("video/") } ?: "video/mp4"
            return LocalVideo(uri, name, mime, size, duration?.takeIf { it > 0 }, video, audio, width, height)
        }

        private fun MediaFormat.intOrNull(key: String) = if (containsKey(key)) getInteger(key) else null
    }
}

/** Streams a picked file (a `content://` URI) from any offset, for the media server. */
class ContentUriSource(private val context: Context, private val file: LocalVideo) : MediaSource {
    override val title get() = file.name
    override val mimeType get() = file.mimeType
    override val size get() = file.size
    override val durationMillis get() = file.durationMillis

    override fun open(offset: Long): InputStream {
        val pfd = context.contentResolver.openFileDescriptor(file.uri, "r") ?: throw IOException("Can't open ${file.name}")
        val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        try {
            stream.channel.position(offset)
        } catch (e: Exception) {
            stream.close()
            throw IOException("Can't seek in ${file.name}", e)
        }
        return stream
    }
}

/** The phone's IPv4 address on the TV's subnet (Wi-Fi), so the TV can reach the media server. */
object LocalAddresses {
    fun facing(tvHost: String): InetAddress? {
        val tv = runCatching { InetAddress.getByName(tvHost) as? Inet4Address }.getOrNull()
        val candidates = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { nif -> nif.interfaceAddresses.filter { it.address is Inet4Address }.map { nif.name to it } }
        }.getOrDefault(emptyList())
        if (tv != null) {
            candidates.firstOrNull { (_, a) -> sameSubnet(a.address, tv, a.networkPrefixLength.toInt()) }?.let { return it.second.address }
        }
        return candidates.firstOrNull { (name, _) -> name.startsWith("wlan") }?.second?.address
            ?: candidates.firstOrNull { (name, _) -> !name.startsWith("rmnet") && !name.startsWith("ccmni") }?.second?.address
    }

    private fun sameSubnet(a: InetAddress, b: InetAddress, prefix: Int): Boolean {
        if (prefix !in 1..32) return false
        val x = a.address
        val y = b.address
        val mask = (-1L shl (32 - prefix)).toInt()
        fun int(bytes: ByteArray) = bytes.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
        return int(x) and mask == int(y) and mask
    }
}
