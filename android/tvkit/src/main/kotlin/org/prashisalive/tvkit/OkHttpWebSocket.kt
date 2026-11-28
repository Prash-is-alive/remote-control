package org.prashisalive.tvkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

/**
 * Opens WebSockets with OkHttp (Android counterpart of `NWWebSocket.swift`).
 *
 * * OkHttp sends no `Origin` header unless asked to, which is what the TV needs.
 * * Pings from the TV are answered automatically. The pointer socket relies on this: the TV silently ignores
 *   input on a socket that stops answering its pings.
 * * For `wss://`, the TV's self-signed certificate is checked by [TVTrust] on a client built for **this
 *   connection only**, and the hostname verifier accepts only the TV's host. Nothing app-wide is relaxed.
 */
class OkHttpWebSocketConnector(
    private val base: OkHttpClient = sharedClient,
) : WebSocketConnector {
    override suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport {
        val client = clientFor(base, url, trust, timeoutMillis)
        val socket = OkHttpWebSocket(trust)
        socket.start(client, url)
        try {
            withTimeout(timeoutMillis) { socket.opened.await() }
        } catch (e: TimeoutCancellationException) {
            socket.close()
            throw SocketFailure(TVError.Unreachable, "timed out after $timeoutMillis ms opening $url")
        } catch (e: SocketFailure) {
            throw e
        }
        return socket
    }

    companion object {
        /** One connection pool and dispatcher for every TV connection and icon download. */
        val sharedClient: OkHttpClient by lazy { OkHttpClient.Builder().build() }

        /** A client that trusts only [trust]'s TV for `wss://`/`https://`. */
        fun clientFor(base: OkHttpClient, url: String, trust: TVTrust, timeoutMillis: Long): OkHttpClient {
            val builder = base.newBuilder()
                .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS) // WebSockets sit idle; liveness is checked above this layer
                .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            val scheme = url.substringBefore(':').lowercase()
            if (scheme == "wss" || scheme == "https") {
                val context = SSLContext.getInstance("TLS")
                context.init(null, arrayOf(trust.trustManager), null)
                builder.sslSocketFactory(context.socketFactory, trust.trustManager)
                builder.hostnameVerifier { host, _ -> trust.accepts(host) }
            }
            return builder.build()
        }

        /** Maps a low-level failure to what the app shows, keeping the raw reason for diagnosis. */
        fun failure(t: Throwable, trust: TVTrust, response: Response? = null): SocketFailure {
            if (t is SocketFailure) return t
            val detail = buildString {
                append(t::class.java.simpleName)
                t.message?.let { append(": ").append(it) }
                response?.let { append(" (HTTP ").append(it.code).append(')') }
            }
            val error = when {
                trust.rejectedForPinMismatch -> TVError.CertificateChanged
                t is UnknownHostException || t is ConnectException || t is NoRouteToHostException ||
                    t is SocketTimeoutException -> TVError.Unreachable
                t is SSLException && t.cause is CertificateException -> TVError.Unreachable
                else -> TVError.Unreachable
            }
            return SocketFailure(error, detail)
        }
    }
}

class OkHttpWebSocket internal constructor(private val trust: TVTrust) : WebSocketTransport {
    internal val opened = CompletableDeferred<Unit>()
    private val incoming = Channel<WebSocketMessage>(Channel.UNLIMITED)
    @Volatile private var socket: WebSocket? = null

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            incoming.trySend(WebSocketMessage.Text(text))
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            incoming.trySend(WebSocketMessage.Data(bytes.toByteArray()))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            finish(SocketFailure(TVError.ConnectionLost, "closed by the TV (code $code${if (reason.isEmpty()) "" else ", $reason"})"))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            finish(SocketFailure(TVError.ConnectionLost, "closed (code $code)"))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            finish(OkHttpWebSocketConnector.failure(t, trust, response))
        }
    }

    internal fun start(client: OkHttpClient, url: String) {
        socket = client.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    private fun finish(failure: SocketFailure) {
        opened.completeExceptionally(failure)
        incoming.close(failure)
    }

    override suspend fun send(text: String) {
        val s = socket ?: throw SocketFailure(TVError.ConnectionLost, "not open")
        if (!s.send(text)) throw SocketFailure(TVError.ConnectionLost, "socket closed")
    }

    override suspend fun receive(): WebSocketMessage = try {
        incoming.receive()
    } catch (e: ClosedReceiveChannelException) {
        throw SocketFailure(TVError.ConnectionLost, "closed")
    }

    override fun close() {
        socket?.let { if (!it.close(1000, null)) it.cancel() }
        finish(SocketFailure(TVError.ConnectionLost, "closed"))
    }
}
