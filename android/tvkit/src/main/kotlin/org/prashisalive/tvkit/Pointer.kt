package org.prashisalive.tvkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.net.URI
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/** Remote buttons the TV accepts on the pointer socket (`ALLOWED_BUTTONS`). Port of `Pointer.swift`. */
enum class RemoteButton(val raw: String) {
    Up("UP"), Down("DOWN"), Left("LEFT"), Right("RIGHT"), Enter("ENTER"),
    Back("BACK"), Home("HOME"), Menu("MENU"), Exit("EXIT"), Info("INFO"),
    Mute("MUTE"), VolumeUp("VOLUMEUP"), VolumeDown("VOLUMEDOWN"),
    ChannelUp("CHANNELUP"), ChannelDown("CHANNELDOWN"),
    Play("PLAY"), Pause("PAUSE"), Stop("STOP"), Rewind("REWIND"), FastForward("FASTFORWARD"),
    Red("RED"), Green("GREEN"), Yellow("YELLOW"), Blue("BLUE"),
    Asterisk("ASTERISK"), CC("CC"), Dash("DASH"), Guide("GUIDE"), List("LIST"),
    Digit0("0"), Digit1("1"), Digit2("2"), Digit3("3"), Digit4("4"),
    Digit5("5"), Digit6("6"), Digit7("7"), Digit8("8"), Digit9("9");

    companion object {
        fun digit(n: Int): RemoteButton? = entries.firstOrNull { it.raw == n.toString() }
    }
}

/** One message on the pointer socket, in the TV's line format. Moves are clamped to ±500, scrolls to ±200. */
sealed interface PointerMessage {
    data class Button(val button: RemoteButton) : PointerMessage
    data class Move(val dx: Int, val dy: Int) : PointerMessage
    data object Click : PointerMessage
    data class Scroll(val dx: Int, val dy: Int) : PointerMessage

    val text: String
        get() = when (this) {
            is Button -> "type:button\nname:${button.raw}\n\n"
            is Move -> "type:move\ndx:${dx.coerceIn(-500, 500)}\ndy:${dy.coerceIn(-500, 500)}\ndown:0\n\n"
            Click -> "type:click\n\n"
            is Scroll -> "type:scroll\ndx:${dx.coerceIn(-200, 200)}\ndy:${dy.coerceIn(-200, 200)}\n\n"
        }

    /** Two consecutive moves (or scrolls) collapse into one when the sum still fits. */
    fun merged(next: PointerMessage): PointerMessage? = when {
        this is Move && next is Move && abs(dx + next.dx) <= 500 && abs(dy + next.dy) <= 500 ->
            Move(dx + next.dx, dy + next.dy)
        this is Scroll && next is Scroll && abs(dx + next.dx) <= 200 && abs(dy + next.dy) <= 200 ->
            Scroll(dx + next.dx, dy + next.dy)
        else -> null
    }
}

/**
 * The TV's second "pointer input" socket: buttons, pointer moves, clicks and scrolling.
 *
 * Ask the main socket for `com.webos.service.networkinput/getPointerInputSocket`, which returns `socketPath`
 * (a ws:// or wss:// URL that changes every session), open a WebSocket to it, and send text frames. Opened
 * lazily (or ahead of the first press), reopened once if a send fails. A drain loop keeps reading so the TV's
 * pings are answered; a socket that stops answering is silently ignored by the TV.
 */
class PointerSocket(
    private val connector: WebSocketConnector,
    private val socketURL: suspend () -> String,
    private val trust: suspend () -> TVTrust,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val confined = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)
    private var socket: WebSocketTransport? = null
    private var opening: Deferred<WebSocketTransport>? = null
    private val eventLog = ArrayDeque<String>()

    /** The last few things that happened to the socket, newest last (Run diagnosis). */
    suspend fun events(): List<String> = withContext(confined) { eventLog.toList() }

    suspend fun isOpen(): Boolean = withContext(confined) { socket != null }

    private fun note(text: String) {
        eventLog.addLast("${LocalTime.now().format(timeFormat)}  $text")
        while (eventLog.size > 12) eventLog.removeFirst()
    }

    suspend fun send(message: PointerMessage): Unit = withContext(confined) {
        for (attempt in 0..1) {
            val s = try {
                openIfNeeded()
            } catch (e: TVError.Pointer) {
                // Opening the socket itself failed (seen as a 5 s TLS stall right after an app launch on the TV):
                // ask the TV for a fresh path and try once more before reporting it.
                if (attempt == 0) {
                    note("retrying after: ${e.detail}")
                    continue
                }
                throw e
            }
            try {
                s.send(message.text)
                return@withContext
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                note("send failed: ${detail(e)}")
                close(s)
                if (attempt == 1) throw TVError.Pointer("sending failed (${detail(e)})")
            }
        }
    }

    /** Opens the socket ahead of the first press. Errors are ignored here; the next [send] reports them. */
    suspend fun prewarm() {
        withContext(confined) { runCatching { openIfNeeded() } }
    }

    private suspend fun openIfNeeded(): WebSocketTransport {
        socket?.let { return it }
        opening?.let { return it.await() }
        val task = scope.async {
            val url = socketURL()
            note("TV gave ${redacted(url)}")
            try {
                connector.connect(url, trust(), 5_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                note("open failed: ${detail(e)}")
                throw TVError.Pointer("couldn't open ${redacted(url)} (${detail(e)})")
            }
        }
        opening = task
        val s = try {
            task.await()
        } finally {
            if (opening === task) opening = null
        }
        socket = s
        note("opened")
        scope.launch { drain(s) }
        return s
    }

    private suspend fun drain(s: WebSocketTransport) {
        try {
            while (true) s.receive()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (socket === s) {
                note("closed by the TV (${detail(e)}); reopens on next use")
                close(s)
            }
        }
    }

    private fun close(s: WebSocketTransport) {
        s.close()
        if (socket === s) socket = null
    }

    /** Closes the socket. Called whenever the main connection drops, since the path changes every session. */
    suspend fun close() = withContext(confined) {
        opening?.cancel()
        socket?.let(::close)
    }

    companion object {
        private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

        /** scheme://host:port/…, without the session-specific path. */
        fun redacted(url: String): String = try {
            val u = URI(url)
            "${u.scheme ?: "?"}://${u.host ?: "?"}:${if (u.port >= 0) u.port.toString() else "default"}${if (u.rawPath.isNullOrEmpty()) "" else "/…"}"
        } catch (_: Exception) {
            "?"
        }

        fun detail(error: Throwable): String = when (error) {
            is SocketFailure -> error.detail
            is TVError -> error.message
            else -> error.message ?: error::class.java.simpleName
        }
    }
}

/** Socket path from a `getPointerInputSocket` reply, with a missing port filled in (see [fillingMissingPort]). */
fun pointerSocketURL(payload: JsonElement, mainPort: Int? = null, mainSecure: Boolean = true): String {
    val path = payload["socketPath"].stringValue
    val scheme = path?.substringBefore("://", "")?.lowercase()
    if (path == null || (scheme != "ws" && scheme != "wss")) throw TVError.TV("The TV didn't provide a pointer socket")
    return fillingMissingPort(path, mainPort, mainSecure)
}

/**
 * Some webOS versions (4.x/5) build the URLs they hand out (pointer socket, icons) from the `Host:` header of
 * the main connection; when that header has no port the TV answers with ports 443/80, where nothing listens.
 * A missing port becomes the main connection's port when the security matches, otherwise the webOS default
 * (3001 for wss/https, 3000 for ws/http). URLs that carry a port are returned unchanged.
 */
fun fillingMissingPort(url: String, mainPort: Int? = null, mainSecure: Boolean = true): String {
    val uri = try {
        URI(url)
    } catch (_: Exception) {
        return url
    }
    if (uri.port != -1 || uri.host == null) return url
    val scheme = uri.scheme?.lowercase() ?: return url
    val secure = scheme == "wss" || scheme == "https"
    if (!secure && scheme != "ws" && scheme != "http") return url
    val port = if (mainPort != null && secure == mainSecure) mainPort else if (secure) 3001 else 3000
    return try {
        URI(uri.scheme, uri.userInfo, uri.host, port, uri.path, uri.query, uri.fragment).toString()
    } catch (_: Exception) {
        url
    }
}
