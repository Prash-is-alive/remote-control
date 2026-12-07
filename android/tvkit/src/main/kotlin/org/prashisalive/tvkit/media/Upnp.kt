package org.prashisalive.tvkit.media

import java.net.URI

/**
 * Small helpers for the UPnP/DLNA XML the TV speaks. The documents are tiny and fixed in shape, so a few regular
 * expressions do the job without an XML parser (Android's parsers log warnings about unsupported security features,
 * and none of them is needed to read a handful of tags).
 */
object UpnpXml {
    fun escape(text: String): String = buildString(text.length + 16) {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    fun unescape(text: String): String {
        if ('&' !in text) return text
        return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);").replace(text) { match ->
            when (val name = match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
                    code?.let { String(Character.toChars(it)) } ?: match.value
                }
            }
        }
    }

    /** The text of the first `<name>` element, any namespace prefix, unescaped and trimmed; null when missing. */
    fun tag(xml: String, name: String): String? =
        Regex("<(?:[\\w-]+:)?${Regex.escape(name)}(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?${Regex.escape(name)}>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.trim()?.let(::unescape)

    /** Every `<name>…</name>` block (raw, not unescaped). */
    fun blocks(xml: String, name: String): List<String> =
        Regex("<(?:[\\w-]+:)?${Regex.escape(name)}(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?${Regex.escape(name)}>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.groupValues[1] }.toList()

    /** The direct children of an element as name → unescaped text (`<a>1</a><b/>` → a=1, b=""). */
    fun children(xml: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var index = 0
        val open = Regex("<(?:[\\w-]+:)?([\\w-]+)(?:\\s[^>]*?)?(/?)>", RegexOption.DOT_MATCHES_ALL)
        while (true) {
            val match = open.find(xml, index) ?: break
            val name = match.groupValues[1]
            if (match.groupValues[2] == "/") {
                out[name] = ""
                index = match.range.last + 1
                continue
            }
            val close = Regex("</(?:[\\w-]+:)?${Regex.escape(name)}>").find(xml, match.range.last + 1) ?: break
            out[name] = unescape(xml.substring(match.range.last + 1, close.range.first).trim())
            index = close.range.last + 1
        }
        return out
    }
}

data class UpnpService(val type: String, val controlURL: String, val eventURL: String?)

/** A UPnP device description: who the renderer is and where its services' control URLs are. */
data class RendererDescription(
    val location: String,
    val friendlyName: String,
    val manufacturer: String?,
    val modelName: String?,
    val modelNumber: String?,
    val deviceType: String?,
    val services: List<UpnpService>,
) {
    val avTransport: UpnpService? get() = service("AVTransport")
    val renderingControl: UpnpService? get() = service("RenderingControl")
    val connectionManager: UpnpService? get() = service("ConnectionManager")

    fun service(kind: String): UpnpService? = services.firstOrNull { it.type.contains(":service:$kind:") }

    val host: String? get() = runCatching { URI(location).host }.getOrNull()

    companion object {
        /** Parses a description fetched from [location]; relative URLs resolve against `URLBase`, else [location]. */
        fun parse(xml: String, location: String): RendererDescription {
            val base = UpnpXml.tag(xml, "URLBase")?.takeIf { it.isNotEmpty() } ?: location
            fun resolve(url: String?): String? = url?.takeIf { it.isNotEmpty() }?.let {
                runCatching { URI(base).resolve(it.replace(" ", "%20")).toString() }.getOrNull() ?: it
            }
            val services = UpnpXml.blocks(xml, "service").mapNotNull { block ->
                val type = UpnpXml.tag(block, "serviceType") ?: return@mapNotNull null
                val control = resolve(UpnpXml.tag(block, "controlURL")) ?: return@mapNotNull null
                UpnpService(type, control, resolve(UpnpXml.tag(block, "eventSubURL")))
            }
            return RendererDescription(
                location = location,
                friendlyName = UpnpXml.tag(xml, "friendlyName") ?: "TV",
                manufacturer = UpnpXml.tag(xml, "manufacturer"),
                modelName = UpnpXml.tag(xml, "modelName"),
                modelNumber = UpnpXml.tag(xml, "modelNumber"),
                deviceType = UpnpXml.tag(xml, "deviceType"),
                services = services,
            )
        }
    }
}

/** A UPnP SOAP fault (`<UPnPError>`), or an HTTP failure without one. */
class UpnpException(val action: String, val httpStatus: Int, val code: Int?, val description: String?) :
    Exception("$action failed: " + (code?.let { "UPnP $it ${description.orEmpty()}".trim() } ?: "HTTP $httpStatus")) {
    /** 701: the TV can't make that transition from its current state (usually: a previous session is still open). */
    val isTransitionNotAvailable get() = code == 701

    companion object {
        fun parse(action: String, status: Int, body: String) = UpnpException(
            action, status,
            UpnpXml.tag(body, "errorCode")?.toIntOrNull(),
            UpnpXml.tag(body, "errorDescription"),
        )
    }
}

/** `H:MM:SS` times as AVTransport uses them. */
object DlnaTime {
    fun format(millis: Long): String {
        val total = (millis.coerceAtLeast(0) / 1000)
        return "%d:%02d:%02d".format(total / 3600, (total / 60) % 60, total % 60)
    }

    /** `H:MM:SS`, `HH:MM:SS.mmm` or `MM:SS`; null for `NOT_IMPLEMENTED`, empty or garbage. */
    fun parse(text: String?): Long? {
        val parts = text?.trim()?.split(':') ?: return null
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toDoubleOrNull() ?: return null }
        val seconds = numbers.fold(0.0) { acc, value -> acc * 60 + value }
        return (seconds * 1000).toLong()
    }

    /** `1:02:03` for an hour or more, else `2:03`, for the UI. */
    fun short(millis: Long): String {
        val total = millis.coerceAtLeast(0) / 1000
        val h = total / 3600
        val m = (total / 60) % 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}

/** One entry of ConnectionManager's `Sink` list: `http-get:*:video/mp4:DLNA.ORG_PN=…`. */
data class SinkFormat(val protocol: String, val network: String, val mime: String, val additional: String) {
    val profile: String? get() = additional.split(';').firstOrNull { it.startsWith("DLNA.ORG_PN=") }?.substringAfter('=')

    companion object {
        fun parseList(sink: String?): List<SinkFormat> = sink.orEmpty().split(',').mapNotNull { entry ->
            val parts = entry.trim().split(':', limit = 4)
            if (parts.size < 3 || parts[2].isEmpty()) null
            else SinkFormat(parts[0], parts[1], parts[2].lowercase(), parts.getOrElse(3) { "*" })
        }

        /** One line per MIME type with its DLNA profiles, e.g. `video/mp4: AVC_MP4_MP_HD_AAC, HEVC_…`. */
        fun summary(formats: List<SinkFormat>): List<String> = formats.groupBy { it.mime }.toSortedMap().map { (mime, entries) ->
            val profiles = entries.mapNotNull { it.profile }.distinct()
            if (profiles.isEmpty()) mime else "$mime: ${profiles.joinToString(", ")}"
        }
    }
}

/** The DIDL-Lite metadata the TV shows (title) and checks (protocolInfo) before it plays a URL. */
object Didl {
    /** DLNA flags: v1.5, streaming transfer mode, background transfer, connection stalling allowed. */
    const val FLAGS = "01700000000000000000000000000000"

    /** `DLNA.ORG_OP=01` says byte-range seeking works (our server supports `Range`). */
    fun contentFeatures(): String = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=$FLAGS"

    fun protocolInfo(mime: String): String = "http-get:*:$mime:${contentFeatures()}"

    fun upnpClass(mime: String): String = when {
        mime.startsWith("audio/") -> "object.item.audioItem.musicTrack"
        mime.startsWith("image/") -> "object.item.imageItem.photo"
        else -> "object.item.videoItem"
    }

    fun item(title: String, url: String, mime: String, size: Long?, durationMillis: Long?): String {
        val e = UpnpXml::escape
        val attributes = buildString {
            append(" protocolInfo=\"").append(e(protocolInfo(mime))).append('"')
            if (size != null && size >= 0) append(" size=\"").append(size).append('"')
            if (durationMillis != null && durationMillis > 0) append(" duration=\"").append(DlnaTime.format(durationMillis)).append(".000\"")
        }
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\">" +
            "<item id=\"smartremote-0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${e(title)}</dc:title>" +
            "<upnp:class>${upnpClass(mime)}</upnp:class>" +
            "<res$attributes>${e(url)}</res>" +
            "</item></DIDL-Lite>"
    }
}
