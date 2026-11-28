package org.prashisalive.tvkit

/** Port of `WebSocketTransport.swift`. */
sealed interface WebSocketMessage {
    data class Text(val text: String) : WebSocketMessage
    class Data(val bytes: ByteArray) : WebSocketMessage
}

/** One open WebSocket. [OkHttpWebSocket] is the real one; tests use a scripted mock. */
interface WebSocketTransport {
    /** Sends a text frame. Throws if the socket is closed. */
    suspend fun send(text: String)

    /** The next text or binary message. Control frames are handled underneath. Throws once the socket is closed. */
    suspend fun receive(): WebSocketMessage

    /** Closes the socket (close frame if possible) and fails any pending [receive]. */
    fun close()
}

/** Opens WebSockets. Injected so tests and the demo TV can hand back fakes. */
interface WebSocketConnector {
    /**
     * Opens a WebSocket to [url] (`ws://` or `wss://`) without an `Origin` header (the TV rejects one with
     * "invalid origin"). [trust] decides about the TV's self-signed certificate on `wss://`.
     */
    suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport
}

/** Monotonic milliseconds. Injected so tests run on virtual time. */
fun interface MonotonicClock {
    fun nowMillis(): Long

    companion object {
        val System = MonotonicClock { java.lang.System.nanoTime() / 1_000_000 }
    }
}
