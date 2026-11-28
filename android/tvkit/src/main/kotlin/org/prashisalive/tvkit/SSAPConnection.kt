package org.prashisalive.tvkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.util.logging.Logger

data class SSAPConfiguration(
    val host: String,
    /** 3001 is the secure socket; newer firmware refuses plain ws:// on 3000. */
    val port: Int = 3001,
    val secure: Boolean = true,
    val connectTimeoutMillis: Long = 5_000,
    val requestTimeoutMillis: Long = 6_000,
    /** Time to press "Allow" on the TV. */
    val pairingTimeoutMillis: Long = 60_000,
    /**
     * A TV that powers off vanishes without closing the socket, so silence is the only signal: after
     * [idlePingMillis] of quiet send a cheap request, give up after [deadAfterMillis] with nothing received.
     */
    val idlePingMillis: Long = 5_000,
    val deadAfterMillis: Long = 12_000,
) {
    val url: String
        get() {
            val hostPart = if (host.contains(':')) "[$host]" else host // IPv6 literal
            return "${if (secure) "wss" else "ws"}://$hostPart:$port/"
        }
}

sealed interface SSAPEvent {
    data object Connected : SSAPEvent
    data class Disconnected(val reason: TVError) : SSAPEvent
    /** The TV is showing its "Allow" prompt. */
    data object PairingPrompt : SSAPEvent
    data object Paired : SSAPEvent
    data object Unpaired : SSAPEvent
    data class Subscription(val uri: String, val payload: JsonElement) : SSAPEvent
}

/**
 * The main SSAP socket to the TV (port of `SSAPConnection.swift` / `backend/tv/connection.py`).
 *
 * Everything runs on one confined dispatcher (like a Swift actor: serialised, but other calls interleave at
 * suspension points). One reader receives every message and hands it to the request waiting for that id, or
 * emits it as a subscription event. A request the TV never answers fails on its own after the request timeout
 * without dropping the connection. Subscriptions are re-sent after every reconnect.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SSAPConnection(
    val configuration: SSAPConfiguration,
    private val connector: WebSocketConnector,
    private val store: PairingStore,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: MonotonicClock = MonotonicClock.System,
) {
    private val confined = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)
    private val log = Logger.getLogger("TVKit.ssap")

    private val eventChannel = Channel<SSAPEvent>(Channel.UNLIMITED)

    /** Connection, pairing and subscription events, in order. One consumer. */
    val events: Flow<SSAPEvent> = eventChannel.receiveAsFlow()

    private var socket: WebSocketTransport? = null
    private var connecting: Deferred<Unit>? = null
    private var connectingSocket: WebSocketTransport? = null
    private var generation = 0
    private val pending = HashMap<String, CompletableDeferred<SSAPIncoming>>()
    private val subscriptions = LinkedHashMap<String, Pair<String, JsonElement?>>()
    private var nextID = 1
    private var holdUntil: Long? = null
    private var signedManifest = true
    private var lastReceived = 0L
    private var lastPingSent = 0L
    private var keepAlive: Job? = null
    private var clientKey: String? = store.clientKey(configuration.host)
    private var pin: String? = store.certificatePin(configuration.host)

    @Volatile var lastError: TVError? = null
        private set

    private suspend fun <T> confined(block: suspend CoroutineScope.() -> T): T = withContext(confined, block)

    // State

    suspend fun isConnected(): Boolean = confined { socket != null }
    suspend fun isPaired(): Boolean = confined { clientKey != null }

    /** True for a short while after the TV was turned off. */
    suspend fun isHolding(): Boolean = confined { holding() }

    private fun holding(): Boolean = holdUntil?.let { clock.nowMillis() < it } ?: false

    /** Trust for other connections to the same TV (pointer socket, icons), with the current pin. */
    suspend fun currentTrust(): TVTrust = confined { TVTrust(configuration.host, pin) }

    // Connect and pair

    /** Connects and authenticates with the stored key. Never shows a pairing prompt: without a key it throws [TVError.NotPaired]. */
    suspend fun connect() = connect(allowPairing = false)

    /** Shows the "Allow" prompt on the TV and waits (up to the pairing timeout) for it to be accepted. */
    suspend fun pair() = confined {
        if (socket != null && clientKey != null) return@confined
        connecting?.let { runCatching { it.await() } }
        if (socket != null && clientKey != null) return@confined
        connect(allowPairing = true)
    }

    private suspend fun connect(allowPairing: Boolean): Unit = confined {
        if (socket != null) return@confined
        connecting?.let {
            it.await()
            return@confined
        }
        if (holding()) {
            lastError = TVError.TurningOff
            throw TVError.TurningOff
        }
        if (!allowPairing && clientKey == null) {
            lastError = TVError.NotPaired
            throw TVError.NotPaired
        }
        val task = scope.async { open(allowPairing) }
        connecting = task
        try {
            task.await()
        } catch (e: Throwable) {
            val failure = TVError.from(e)
            lastError = failure
            throw failure
        } finally {
            if (connecting === task) connecting = null
        }
    }

    private suspend fun open(allowPairing: Boolean) {
        generation += 1
        val attempt = generation
        val trust = TVTrust(configuration.host, pin)

        val s = try {
            connector.connect(configuration.url, trust, configuration.connectTimeoutMillis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw if (trust.rejectedForPinMismatch) TVError.CertificateChanged else TVError.from(e)
        }
        connectingSocket = s
        try {
            register(s, allowPairing)
        } catch (e: Throwable) {
            s.close()
            throw e
        } finally {
            connectingSocket = null
        }
        if (attempt != generation) {
            s.close() // disconnect() was called meanwhile
            throw TVError.ConnectionLost
        }
        // Trust on first use: pin the certificate the TV presented when pairing succeeded.
        val observed = trust.observedFingerprint
        if (pin == null && observed != null) {
            pin = observed
            runCatching { store.setCertificatePin(observed, configuration.host) }
                .onFailure { log.severe("Could not save certificate pin: $it") }
        }

        socket = s
        lastError = null
        lastReceived = clock.nowMillis()
        lastPingSent = 0
        scope.launch { readLoop(s) }
        keepAlive = scope.launch { keepAliveLoop(s) }
        log.info("Connected to TV")
        for ((id, sub) in subscriptions) sendSubscribe(id, sub.first, sub.second, s)
        eventChannel.trySend(SSAPEvent.Connected)
    }

    private class HandshakeTimeout : Exception()

    /** The pairing handshake, before the reader starts (port of `_register`). */
    private suspend fun register(s: WebSocketTransport, allowPairing: Boolean) {
        s.send(TVJson.encode(Registration.message(clientKey, signedManifest)))
        var reply = receiveHandshake(s, configuration.requestTimeoutMillis)
        if (reply.type == "error" && signedManifest) {
            log.info("TV rejected the signed manifest, retrying unsigned")
            signedManifest = false
            s.send(TVJson.encode(Registration.message(clientKey, signed = false)))
            reply = receiveHandshake(s, configuration.requestTimeoutMillis)
        }

        if (reply.type == "response" && reply.payload["pairingType"].stringValue == "PROMPT") {
            if (!allowPairing) {
                // The TV no longer accepts our key and is asking to pair. Forget the key, so the reconnect
                // loop stops; pairing again starts from Settings.
                forgetKey()
                throw TVError.NotPaired
            }
            eventChannel.trySend(SSAPEvent.PairingPrompt)
            reply = try {
                receiveHandshake(s, configuration.pairingTimeoutMillis)
            } catch (_: HandshakeTimeout) {
                throw TVError.PairingTimedOut((configuration.pairingTimeoutMillis / 1000).toInt())
            }
        }

        if (reply.type == "error") {
            val error = reply.error.orEmpty()
            val lower = error.lowercase()
            if ("denied" in lower || "reject" in lower || "403" in error) throw TVError.PairingDeclined
            throw TVError.PairingFailed(error.ifEmpty { "unknown error" })
        }
        val key = reply.payload["client-key"].stringValue
        if (reply.type == "registered" && key != null && key != clientKey) {
            clientKey = key
            runCatching { store.setClientKey(key, configuration.host) }
                .onFailure { log.severe("Could not save the pairing key: $it") }
            log.info("Paired with TV, key saved")
            eventChannel.trySend(SSAPEvent.Paired)
        }
        if (clientKey == null) throw TVError.PairingFailed("TV did not return a client key")
    }

    /** The next JSON message, or [HandshakeTimeout] (which also closes the socket). */
    private suspend fun receiveHandshake(s: WebSocketTransport, timeoutMillis: Long): SSAPIncoming {
        val result = withTimeoutOrNull(timeoutMillis) {
            var incoming: SSAPIncoming? = null
            while (incoming == null) {
                val message = s.receive()
                if (message is WebSocketMessage.Text) incoming = TVJson.decodeOrNull(message.text)?.let(::SSAPIncoming)
            }
            incoming
        }
        if (result == null) {
            s.close()
            throw HandshakeTimeout()
        }
        return result
    }

    /** Drops the connection. Pending requests fail; subscriptions are kept for the next connect. */
    suspend fun disconnect(reason: TVError = TVError.ConnectionLost) = confined {
        generation += 1
        connecting?.cancel()
        connectingSocket?.close()
        socket?.let { drop(it, reason) }
    }

    /** Forget this remote: drop the connection and delete the key and pinned certificate. */
    suspend fun unpair() = confined {
        disconnect(TVError.NotPaired)
        forgetKey()
        pin = null
        runCatching { store.setCertificatePin(null, configuration.host) }
        signedManifest = true
        lastError = TVError.NotPaired
    }

    private fun forgetKey() {
        clientKey = null
        runCatching { store.setClientKey(null, configuration.host) }
        eventChannel.trySend(SSAPEvent.Unpaired)
    }

    /** Accept whatever certificate the TV presents next (after the user confirmed a certificate change). */
    suspend fun trustNewCertificate() = confined {
        pin = null
        runCatching { store.setCertificatePin(null, configuration.host) }
        if (lastError == TVError.CertificateChanged) lastError = null
    }

    /** Refuse to reconnect for a while: a TV that is shutting down stays reachable for several seconds. */
    suspend fun holdOff(millis: Long) = confined { holdUntil = clock.nowMillis() + millis }

    suspend fun releaseHold() = confined { holdUntil = null }

    // Reader and keep-alive

    private suspend fun readLoop(s: WebSocketTransport) {
        var reason: TVError = TVError.ConnectionLost
        try {
            while (true) {
                val message = s.receive()
                if (socket !== s) return
                lastReceived = clock.nowMillis()
                val text = (message as? WebSocketMessage.Text)?.text ?: continue
                val json = TVJson.decodeOrNull(text) ?: continue
                dispatch(SSAPIncoming(json))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            reason = TVError.from(e)
        }
        drop(s, reason)
    }

    private fun dispatch(message: SSAPIncoming) {
        val id = message.id ?: return
        pending.remove(id)?.let {
            it.complete(message)
            return
        }
        val (uri, _) = subscriptions[id] ?: return
        val failure = message.failure
        if (failure != null) {
            log.warning("Subscription to $uri failed: $failure")
            return
        }
        eventChannel.trySend(SSAPEvent.Subscription(uri, message.payload))
    }

    private suspend fun keepAliveLoop(s: WebSocketTransport) {
        val tick = minOf(configuration.idlePingMillis, 1_000)
        while (true) {
            delay(tick)
            if (socket !== s) return
            val now = clock.nowMillis()
            val silent = now - lastReceived
            if (silent > configuration.deadAfterMillis) {
                drop(s, TVError.Unreachable)
                return
            }
            // OkHttp has no public ping, so ask the TV something cheap; any reply counts as a sign of life.
            if (silent >= configuration.idlePingMillis && now - lastPingSent >= configuration.idlePingMillis) {
                lastPingSent = now
                val text = TVJson.encode(SSAPMessage.request("ping_${nextID++}", POWER_STATE_URI, null))
                scope.launch { runCatching { s.send(text) } }
            }
        }
    }

    private fun drop(s: WebSocketTransport, reason: TVError) {
        if (socket !== s) return // already replaced by a newer connection
        socket = null
        lastError = reason
        keepAlive?.cancel()
        keepAlive = null
        s.close()
        val waiting = pending.values.toList()
        pending.clear()
        waiting.forEach { it.completeExceptionally(reason) }
        log.warning("TV connection lost: ${reason.message}")
        eventChannel.trySend(SSAPEvent.Disconnected(reason))
    }

    // Requests and subscriptions

    private class SendFailure(val error: TVError) : Exception()

    /**
     * Sends an `ssap://` request and returns the response payload (port of `request()`). Connects first if
     * needed; a socket found dead while sending is replaced once and the request retried.
     */
    suspend fun request(uri: String, payload: JsonElement? = null, timeoutMillis: Long? = null): JsonElement = confined {
        var lastFailure: TVError = TVError.ConnectionLost
        repeat(2) {
            connect()
            val s = socket ?: throw (lastError ?: TVError.ConnectionLost)
            val id = "req_${nextID++}"
            val text = TVJson.encode(SSAPMessage.request(id, uri, payload))
            val deferred = CompletableDeferred<SSAPIncoming>()
            pending[id] = deferred
            scope.launch { transmit(text, id, s) }
            val reply = try {
                withTimeout(timeoutMillis ?: configuration.requestTimeoutMillis) { deferred.await() }
            } catch (_: TimeoutCancellationException) {
                throw TVError.Timeout(uri)
            } catch (e: SendFailure) {
                lastFailure = e.error
                return@repeat // the socket was dead: reconnect once and retry
            } finally {
                pending.remove(id)
            }
            reply.failure?.let { throw TVError.TV(it) }
            return@confined reply.payload
        }
        throw lastFailure
    }

    private suspend fun transmit(text: String, id: String, s: WebSocketTransport) {
        try {
            s.send(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val failure = TVError.from(e)
            pending.remove(id)?.completeExceptionally(SendFailure(failure))
            drop(s, failure)
        }
    }

    /** Delivers the value now (once connected) and every time it changes, as subscription events. Survives reconnects. */
    suspend fun subscribe(uri: String, payload: JsonElement? = null): String = confined {
        val id = "sub_${nextID++}"
        subscriptions[id] = uri to payload
        socket?.let { sendSubscribe(id, uri, payload, it) }
        id
    }

    private fun sendSubscribe(id: String, uri: String, payload: JsonElement?, s: WebSocketTransport) {
        val text = TVJson.encode(SSAPMessage.subscribe(id, uri, payload))
        scope.launch {
            try {
                s.send(text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                log.warning("Could not subscribe to $uri")
            }
        }
    }

    /** Stops everything for good (the controller replaced this connection). */
    suspend fun shutdown() {
        disconnect(TVError.ConnectionLost)
        scope.cancel()
        eventChannel.close()
    }

    companion object {
        const val POWER_STATE_URI = "com.webos.service.tvpower/power/getPowerState"
    }
}
