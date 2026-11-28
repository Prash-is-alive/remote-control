package org.prashisalive.tvkit

import java.net.URI
import kotlin.math.ceil

/**
 * Live typing: what to send so the TV's text field matches the phone's (port of `KeyboardDiff.swift`).
 * Compares code points, like JavaScript's `[...string]`: keep the common prefix, delete the rest of the old
 * text, insert the rest of the new.
 */
data class KeyboardEdit(val delete: Int, val insert: String) {
    val isEmpty: Boolean get() = delete == 0 && insert.isEmpty()

    companion object {
        fun between(old: String, new: String): KeyboardEdit {
            val a = old.codePoints().toArray()
            val b = new.codePoints().toArray()
            var same = 0
            while (same < a.size && same < b.size && a[same] == b[same]) same++
            val inserted = StringBuilder()
            for (i in same until b.size) inserted.appendCodePoint(b[i])
            return KeyboardEdit(a.size - same, inserted.toString())
        }
    }
}

/** Extracts a YouTube video id from whatever the user pasted (port of `YouTubeLink.swift`). */
object YouTubeLink {
    const val APP_ID = "youtube.leanback.v4"
    private val pathPrefixes = setOf("shorts", "embed", "live", "v", "e")
    private val videoIDPattern = Regex("[A-Za-z0-9_-]{11}")
    private val urlInText =
        Regex("""(?i)(?:https?://)?(?:[\w-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/\S*""")

    /**
     * The 11-character video id, or null. Accepts a bare id, any youtube.com / youtu.be / m. / music. /
     * shorts / live / embed link, and text that merely contains a link.
     */
    fun videoID(text: String?): String? {
        val trimmed = text.orEmpty().trim()
        if (isVideoID(trimmed)) return trimmed
        var link = urlInText.find(trimmed)?.value ?: return null
        if (!link.contains("://")) link = "https://$link"
        val uri = try {
            URI(link)
        } catch (_: Exception) {
            return null
        }
        val host = uri.host.orEmpty().lowercase()
        val pathParts = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val v = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { item ->
            val (name, value) = item.split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            value.takeIf { name == "v" && it.isNotEmpty() }
        }
        val candidate = when {
            host == "youtu.be" || host.endsWith(".youtu.be") -> pathParts.firstOrNull()
            v != null -> v
            pathParts.size >= 2 && pathParts[0].lowercase() in pathPrefixes -> pathParts[1]
            else -> null
        }
        return candidate?.takeIf(::isVideoID)
    }

    /** The YouTube TV app ignores a bare contentId; it plays a /tv?v= link passed as contentTarget. */
    fun launchParams(videoID: String) = obj("contentTarget" to "https://www.youtube.com/tv?v=$videoID")

    internal fun isVideoID(s: String) = videoIDPattern.matches(s)
}

/**
 * Sleep timer bookkeeping (port of `SleepTimer.swift`). Times are epoch milliseconds.
 * [Mode.OnTV]: the TV runs the countdown. [Mode.InApp]: the app (and on Android, an alarm) turns the TV off.
 */
data class SleepTimer(val endsAtMillis: Long, val mode: Mode) {
    enum class Mode { OnTV, InApp }

    enum class Due { NotYet, TurnOff, Expired, HandledByTV }

    fun remainingMillis(nowMillis: Long): Long = maxOf(0, endsAtMillis - nowMillis)

    fun check(nowMillis: Long): Due = when {
        nowMillis < endsAtMillis -> Due.NotYet
        mode == Mode.OnTV -> Due.HandledByTV
        nowMillis - endsAtMillis <= LATE_GRACE_MILLIS -> Due.TurnOff
        else -> Due.Expired
    }

    companion object {
        /** The choices offered (same as the web app). */
        val choices = listOf(15, 30, 45, 60, 90, 120)

        /** A deadline missed by more than this is dropped instead of acted on. */
        const val LATE_GRACE_MILLIS = 10 * 60 * 1000L
        const val MAX_MINUTES = 12 * 60

        fun starting(minutes: Int, mode: Mode, nowMillis: Long): SleepTimer =
            SleepTimer(nowMillis + minOf(minutes, MAX_MINUTES) * 60_000L, mode)

        /** "15 min", "1 h 30 min", "2 h" (rounds up). */
        fun format(millis: Long): String {
            val minutes = ceil(millis / 60_000.0).toInt()
            if (minutes < 60) return "$minutes min"
            val rest = minutes % 60
            return if (rest == 0) "${minutes / 60} h" else "${minutes / 60} h $rest min"
        }
    }
}
