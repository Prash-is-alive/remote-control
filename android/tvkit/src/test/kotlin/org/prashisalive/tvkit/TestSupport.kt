@file:OptIn(ExperimentalCoroutinesApi::class)

package org.prashisalive.tvkit

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.fail

/** A scripted WebSocket (port of `MockWebSocket.swift`). [onSend] decides what the "TV" answers to each message. */
class MockWebSocket(private val onSend: (String) -> List<String> = { emptyList() }) : WebSocketTransport {
    private val inbox = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val lock = Any()
    private val sentTexts = mutableListOf<String>()
    @Volatile var isClosed = false
        private set
    @Volatile private var sendsFail = false

    /** From now on every send fails, but the socket isn't closed (a half-dead TCP connection). */
    fun breakSends() {
        sendsFail = true
    }

    val sent: List<String> get() = synchronized(lock) { sentTexts.toList() }
    val sentJSON: List<JsonElement> get() = sent.mapNotNull { TVJson.decodeOrNull(it) }

    /** Keep-alive requests the connection sent (the Kotlin port pings with an SSAP request, not a ping frame). */
    val pings: Int get() = sentJSON.count { it["id"].stringValue?.startsWith("ping_") == true }

    /** Delivers a message from the "TV". */
    fun deliver(text: String) {
        if (!isClosed) inbox.trySend(WebSocketMessage.Text(text))
    }

    fun deliver(json: JsonElement) = deliver(TVJson.encode(json))

    override suspend fun send(text: String) {
        if (isClosed || sendsFail) throw TVError.ConnectionLost
        // Replies first, then record: a test that sees the message in `sent` can rely on the replies being queued.
        onSend(text).forEach(::deliver)
        synchronized(lock) { sentTexts += text }
    }

    override suspend fun receive(): WebSocketMessage = try {
        inbox.receive()
    } catch (_: ClosedReceiveChannelException) {
        throw TVError.ConnectionLost
    }

    override fun close() {
        isClosed = true
        inbox.close()
    }
}

/** Hands out sockets made by [make], recording the URLs asked for. */
class MockConnector(private val make: (String) -> MockWebSocket) : WebSocketConnector {
    private val lock = Any()
    private val urlList = mutableListOf<String>()
    private val socketList = mutableListOf<MockWebSocket>()

    val urls: List<String> get() = synchronized(lock) { urlList.toList() }
    val sockets: List<MockWebSocket> get() = synchronized(lock) { socketList.toList() }

    override suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport {
        synchronized(lock) { urlList += url }
        val socket = make(url)
        synchronized(lock) { socketList += socket }
        return socket
    }
}

/** Builds TV replies. */
object TVReply {
    fun registered(key: String = "key-1") = TVJson.encode(obj("id" to "register_0", "type" to "registered", "payload" to mapOf("client-key" to key)))

    val prompt = TVJson.encode(obj("id" to "register_0", "type" to "response", "payload" to mapOf("pairingType" to "PROMPT", "returnValue" to true)))

    fun error(id: String, text: String) = TVJson.encode(obj("id" to id, "type" to "error", "error" to text, "payload" to emptyMap<String, Any>()))

    fun response(id: String, payload: Any?) = TVJson.encode(obj("id" to id, "type" to "response", "payload" to payload))
}

val String.json: JsonElement get() = TVJson.decodeOrNull(this) ?: JsonNull

/**
 * A scripted TV behind a MockWebSocket: answers register and the requests in [answers] (null = never answered).
 * Keep-alive pings (`ping_N` requests) are answered when [answerPings].
 */
fun scriptedTV(
    key: String = "key-1",
    prompt: Boolean = false,
    rejectSigned: Boolean = false,
    answerPings: Boolean = true,
    answers: (String, JsonElement) -> Map<String, Any?>? = { _, _ -> emptyMap() },
): MockWebSocket = MockWebSocket { text ->
    val message = text.json
    val id = message["id"].stringValue.orEmpty()
    when (message["type"].stringValue) {
        "register" -> when {
            rejectSigned && message["payload"]["manifest"]["signatures"] != null -> listOf(TVReply.error(id, "invalid signature"))
            message["payload"]["client-key"].stringValue == key && !prompt -> listOf(TVReply.registered(key))
            prompt -> listOf(TVReply.prompt)
            else -> listOf(TVReply.registered(key))
        }
        "request" -> {
            if (id.startsWith("ping_")) {
                if (answerPings) listOf(TVReply.response(id, mapOf("state" to "Active", "returnValue" to true))) else emptyList()
            } else {
                val uri = message["uri"].stringValue.orEmpty().removePrefix("ssap://")
                val payload = answers(uri, message["payload"] ?: JsonObject(emptyMap()))
                if (payload == null) {
                    emptyList()
                } else {
                    val body = if ("returnValue" in payload) payload else payload + ("returnValue" to true)
                    listOf(TVReply.response(id, body))
                }
            }
        }
        else -> emptyList()
    }
}

/** Fast timeouts for tests. */
fun testSSAPConfig(host: String = "10.0.0.2") = SSAPConfiguration(
    host = host,
    connectTimeoutMillis = 2_000,
    requestTimeoutMillis = 300,
    pairingTimeoutMillis = 400,
    idlePingMillis = 100,
    deadAfterMillis = 400,
)

fun TestScope.testDispatcher(): CoroutineDispatcher = StandardTestDispatcher(testScheduler)

fun TestScope.testClock() = MonotonicClock { testScheduler.currentTime }

/** Polls (on virtual time) until [condition] holds. */
suspend fun TestScope.eventually(timeoutMillis: Long = 3_000, condition: suspend () -> Boolean): Boolean {
    val deadline = testScheduler.currentTime + timeoutMillis
    while (testScheduler.currentTime < deadline) {
        if (condition()) return true
        delay(10)
    }
    return condition()
}

/** Polls on real time (loopback tests against real sockets). */
suspend fun eventuallyReal(timeoutMillis: Long = 3_000, condition: suspend () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        delay(10)
    }
    return condition()
}

/** Asserts that [block] throws exactly [expected]. */
suspend fun expectError(expected: TVError, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: TVError) {
        assertEquals(expected, e)
        return
    }
    fail("Expected $expected")
}

class Counter {
    private val n = AtomicInteger()
    fun increment() = n.incrementAndGet()
    val value get() = n.get()
}

fun TestScope.connection(
    connector: WebSocketConnector,
    store: PairingStore = InMemoryPairingStore(clientKeys = mapOf("10.0.0.2" to "key-1")),
    config: SSAPConfiguration = testSSAPConfig(),
) = SSAPConnection(config, connector, store, testDispatcher(), testClock())

/** Runs [block] and always stops the connection's loops, so runTest doesn't spin on the keep-alive. */
suspend fun <T> SSAPConnection.use(block: suspend (SSAPConnection) -> T): T = try {
    block(this)
} finally {
    shutdown()
}
