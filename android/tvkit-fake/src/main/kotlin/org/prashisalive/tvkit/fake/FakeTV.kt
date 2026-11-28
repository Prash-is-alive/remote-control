package org.prashisalive.tvkit.fake

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.prashisalive.tvkit.Foreground
import org.prashisalive.tvkit.SSAPConnection
import org.prashisalive.tvkit.SocketFailure
import org.prashisalive.tvkit.TVError
import org.prashisalive.tvkit.TVJson
import org.prashisalive.tvkit.TVTrust
import org.prashisalive.tvkit.WebSocketConnector
import org.prashisalive.tvkit.WebSocketMessage
import org.prashisalive.tvkit.WebSocketTransport
import org.prashisalive.tvkit.get
import org.prashisalive.tvkit.intValue
import org.prashisalive.tvkit.json
import org.prashisalive.tvkit.obj
import org.prashisalive.tvkit.stringValue
import java.net.URI

/**
 * A fake LG webOS TV, in process (port of `FakeTV.swift`). It is a [WebSocketConnector]: `connect` hands back
 * transports that speak enough SSAP for the app and the tests. It pairs, answers requests, pushes subscription
 * updates, hands out a pointer socket and records what it was sent. No real sockets, so the demo TV needs no
 * network permission.
 */
class FakeTV(
    val options: Options = Options(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : WebSocketConnector {
    data class Options(
        /** What happens when a remote without the right key registers. */
        val pairing: Pairing = Pairing.Accept(afterMillis = 1_500),
        val clientKey: String = "fake-client-key",
        /** Reply to the signed manifest with an error, like some firmware does. */
        val rejectSignedManifest: Boolean = false,
        /** Requests the TV never answers. */
        val ignoredURIs: Set<String> = emptySet(),
        val modelName: String = "OLED55C1 (demo)",
    )

    sealed interface Pairing {
        data class Accept(val afterMillis: Long) : Pairing

        /** The user pressed Deny (answered after 50 ms). */
        data object Decline : Pairing

        /** Nobody answers the prompt. */
        data object Never : Pairing
    }

    /** The TV's state. Read a snapshot with [state]; change it with [update]. */
    data class State(
        var power: String = "Active",
        var volume: Int = 12,
        var muted: Boolean = false,
        var foreground: String = "netflix",
        var homeShowing: Boolean = false,
        var text: String = "",
        var toasts: List<String> = emptyList(),
        /** Request URIs received (keep-alive pings left out). */
        var requests: List<String> = emptyList(),
        var registrations: List<JsonElement> = emptyList(),
        var pointerMessages: List<String> = emptyList(),
        /** Answers nothing: a TV that lost power without closing its sockets. */
        var silent: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val s = State()
    private val connections = LinkedHashSet<Socket>()
    /** uri -> (socket, subscription id) */
    private val subscriptions = LinkedHashMap<String, MutableList<Pair<Socket, String>>>()
    @Volatile private var stopped = false
    @Volatile private var host = "demo.tv"

    val state: State get() = synchronized(lock) { s.copy() }

    fun update(block: (State) -> Unit) {
        synchronized(lock) { block(s) }
        pushAll()
    }

    /** A Wake-on-LAN packet arriving. */
    fun wake() = update { it.power = "Active" }

    /** Stops answering anything: a TV that lost power without closing the socket. */
    fun goSilent() = update { it.silent = true }

    /** Drops every client socket, like a TV that just closed its sockets. */
    fun closeAllConnections() {
        val all = synchronized(lock) { connections.toList() }
        all.forEach { it.close() }
    }

    /** Nothing listens any more (connections are refused) until [start]. */
    fun stop() {
        stopped = true
        closeAllConnections()
    }

    fun start() {
        stopped = false
    }

    override suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport {
        if (stopped) throw SocketFailure(TVError.Unreachable, "connection refused (demo TV stopped)")
        val uri = URI(url)
        val pointer = uri.path.orEmpty().endsWith(POINTER_PATH)
        if (!pointer) {
            val power = synchronized(lock) { s.power }
            if (power !in ON_STATES) throw SocketFailure(TVError.Unreachable, "timed out (demo TV is $power)")
            uri.host?.let { host = it }
        }
        val socket = Socket(pointer)
        synchronized(lock) { connections += socket }
        return socket
    }

    private inner class Socket(val pointer: Boolean) : WebSocketTransport {
        private val inbox = Channel<WebSocketMessage>(Channel.UNLIMITED)
        @Volatile var closed = false
            private set

        override suspend fun send(text: String) {
            if (closed) throw SocketFailure(TVError.ConnectionLost, "closed")
            if (synchronized(lock) { s.silent }) return
            if (pointer) handlePointer(text) else handle(text, this)
        }

        override suspend fun receive(): WebSocketMessage = try {
            inbox.receive()
        } catch (_: ClosedReceiveChannelException) {
            throw SocketFailure(TVError.ConnectionLost, "closed by the TV")
        }

        override fun close() {
            closed = true
            inbox.close()
            synchronized(lock) {
                connections.remove(this)
                subscriptions.values.forEach { list -> list.removeAll { it.first === this } }
            }
        }

        fun reply(message: JsonElement) {
            if (!closed) inbox.trySend(WebSocketMessage.Text(TVJson.encode(message)))
        }
    }

    // SSAP

    private fun handle(text: String, socket: Socket) {
        val message = TVJson.decodeOrNull(text) ?: return
        val id = message["id"].stringValue.orEmpty()
        val uri = message["uri"].stringValue.orEmpty().removePrefix("ssap://")
        val payload = message["payload"] ?: JsonObject(emptyMap())

        when (message["type"].stringValue) {
            "register" -> {
                synchronized(lock) { s.registrations = s.registrations + message }
                register(id, payload, socket)
            }
            "subscribe" -> {
                synchronized(lock) { subscriptions.getOrPut(uri) { mutableListOf() } += socket to id }
                subscriptionPayload(uri)?.let { socket.reply(obj("id" to id, "type" to "response", "payload" to it)) }
            }
            "request" -> {
                val ping = id.startsWith("ping_")
                if (!ping) synchronized(lock) { s.requests = s.requests + uri }
                if (uri in options.ignoredURIs) return
                when (val result = respond(uri, payload)) {
                    is Result.Ok -> socket.reply(
                        obj("id" to id, "type" to "response", "payload" to JsonObject(result.body + ("returnValue" to json(true)))),
                    )
                    is Result.Failed -> socket.reply(obj("id" to id, "type" to "error", "error" to result.text, "payload" to emptyMap<String, Any>()))
                }
                if (!ping) pushAll()
                if (uri == "system/turnOff") {
                    scope.launch {
                        delay(300)
                        closeAllConnections() // the TV leaves the network
                    }
                }
            }
        }
    }

    private fun register(id: String, payload: JsonElement, socket: Socket) {
        val signed = payload["manifest"]["signatures"] != null
        if (signed && options.rejectSignedManifest) {
            socket.reply(obj("id" to id, "type" to "error", "error" to "500 Application error: invalid signature", "payload" to emptyMap<String, Any>()))
            return
        }
        val registered = obj("id" to id, "type" to "registered", "payload" to mapOf("client-key" to options.clientKey))
        if (payload["client-key"].stringValue == options.clientKey) {
            socket.reply(registered)
            return
        }
        socket.reply(obj("id" to id, "type" to "response", "payload" to mapOf("pairingType" to "PROMPT", "returnValue" to true)))
        when (val pairing = options.pairing) {
            is Pairing.Accept -> scope.launch {
                delay(pairing.afterMillis)
                socket.reply(registered)
            }
            Pairing.Decline -> scope.launch {
                delay(50)
                socket.reply(obj("id" to id, "type" to "error", "error" to "403 User denied access", "payload" to emptyMap<String, Any>()))
            }
            Pairing.Never -> Unit
        }
    }

    private sealed interface Result {
        class Ok(val body: Map<String, JsonElement> = emptyMap()) : Result
        class Failed(val text: String) : Result
    }

    private fun ok(vararg pairs: Pair<String, Any?>) = Result.Ok(obj(*pairs))

    private fun respond(uri: String, payload: JsonElement): Result = synchronized(lock) {
        when (uri) {
            "com.webos.service.networkinput/getPointerInputSocket" ->
                ok("socketPath" to "ws://$host:3000$POINTER_PATH")
            SSAPConnection.POWER_STATE_URI -> ok("state" to s.power)
            "system/turnOff" -> {
                s.power = "Power Off"
                ok()
            }
            "com.webos.service.tvpower/power/turnOffScreen" ->
                if (s.power == "Screen Off") Result.Failed("500 Application error") else {
                    s.power = "Screen Off"
                    ok()
                }
            "com.webos.service.tvpower/power/turnOnScreen" ->
                if (s.power == "Active") Result.Failed("500 Application error") else {
                    s.power = "Active"
                    ok()
                }
            "audio/getVolume" -> Result.Ok(volumePayload(s))
            "audio/setVolume" -> {
                s.volume = payload["volume"].intValue ?: s.volume
                ok()
            }
            "audio/getSoundOutput" -> ok("soundOutput" to "tv_speaker")
            "com.webos.applicationManager/listLaunchPoints" -> ok("launchPoints" to apps)
            Foreground.URI -> Result.Ok(foregroundPayload(s))
            "system.launcher/launch" -> {
                s.foreground = payload["id"].stringValue ?: s.foreground
                s.homeShowing = false
                ok()
            }
            "tv/getExternalInputList", "com.webos.service.eim/getAllInputStatus" -> ok("devices" to inputs)
            "tv/switchInput" -> {
                val inputID = payload["inputId"].stringValue
                inputs.firstOrNull { it["id"] == inputID }?.let {
                    s.foreground = it["appId"] as? String ?: s.foreground
                    s.homeShowing = false
                }
                ok()
            }
            "com.webos.service.ime/insertText" -> {
                s.text += payload["text"].stringValue.orEmpty()
                ok()
            }
            "com.webos.service.ime/deleteCharacters" -> {
                val points = s.text.codePoints().toArray()
                val keep = (points.size - (payload["count"].intValue ?: 0)).coerceAtLeast(0)
                s.text = String(points, 0, keep)
                ok()
            }
            "com.webos.service.ime/sendEnterKey" -> {
                s.text = ""
                ok()
            }
            "system.notifications/createToast" -> {
                s.toasts = s.toasts + payload["message"].stringValue.orEmpty()
                ok("toastId" to "1")
            }
            "com.webos.service.update/getCurrentSWInformation" -> ok(
                "product_name" to "webOSTV 6.0", "major_ver" to "03", "minor_ver" to "21.30",
                "country" to "IN", "language_code" to "en-IN", "device_id" to "aa:bb:cc:00:11:23",
            )
            "system/getSystemInfo" -> ok("modelName" to options.modelName, "receiverType" to "dvb")
            "config/getConfigs" -> ok(
                "configs" to mapOf(
                    "tv.model.TVBrandName" to "LG", "tv.model.moduleInchType" to "55", "tv.model.displayType" to "OLED DISPLAY",
                    "tv.model.supportHDR" to true, "tv.model.supportDolbyVisionHDR" to true, "tv.model.supportVRR" to "vrr_on",
                    "tv.model.serialnumber" to "DEMO000000", "tv.nyx.firmwareVersion" to "03.21.30", "tv.model.supportWol" to true,
                    "tv.model.instantBoot" to "quickStartPlus",
                ),
            )
            "com.webos.service.connectionmanager/getinfo" -> ok(
                "wiredInfo" to mapOf("macAddress" to "aa:bb:cc:00:11:22", "state" to "disconnected"),
                "wifiInfo" to mapOf("macAddress" to "aa:bb:cc:00:11:23", "state" to "connected"),
            )
            "settings/getSystemSettings" -> {
                val key = payload["keys"][0].stringValue.orEmpty()
                val values = mapOf("deviceName" to "Living room TV", "backlight" to 80)
                ok("settings" to (values[key]?.let { mapOf(key to it) } ?: emptyMap()))
            }
            else -> Result.Failed("404 no such service or method")
        }
    }

    private fun volumePayload(state: State): Map<String, JsonElement> =
        obj("volumeStatus" to mapOf("volume" to state.volume, "muteStatus" to state.muted))

    private fun foregroundPayload(state: State): Map<String, JsonElement> {
        val windows = mutableListOf<Map<String, String>>(mapOf("appId" to state.foreground, "windowType" to "_WEBOS_WINDOW_TYPE_CARD"))
        if (state.homeShowing) windows += mapOf("appId" to Foreground.HOME_APP_ID, "windowType" to "_WEBOS_WINDOW_TYPE_HOME")
        return obj("foregroundAppInfo" to windows)
    }

    private fun subscriptionPayload(uri: String): JsonElement? {
        val state = synchronized(lock) { s.copy() }
        return when (uri) {
            "audio/getVolume" -> JsonObject(volumePayload(state))
            Foreground.URI -> JsonObject(foregroundPayload(state))
            SSAPConnection.POWER_STATE_URI -> obj("state" to state.power)
            else -> null
        }
    }

    /** Sends every subscriber the current values (the real TV only sends changes; resending is harmless). */
    private fun pushAll() {
        val (subs, silent) = synchronized(lock) { subscriptions.mapValues { it.value.toList() } to s.silent }
        if (silent) return
        for ((uri, targets) in subs) {
            val payload = subscriptionPayload(uri) ?: continue
            for ((socket, id) in targets) socket.reply(obj("id" to id, "type" to "response", "payload" to payload))
        }
    }

    // Pointer socket

    private fun handlePointer(text: String) {
        synchronized(lock) {
            s.pointerMessages = s.pointerMessages + text
            if (!text.startsWith("type:button")) return@synchronized
            when (text.lineSequence().firstOrNull { it.startsWith("name:") }?.removePrefix("name:")) {
                "VOLUMEUP" -> {
                    s.volume = minOf(100, s.volume + 1)
                    s.muted = false
                }
                "VOLUMEDOWN" -> s.volume = maxOf(0, s.volume - 1)
                "MUTE" -> s.muted = !s.muted
                "HOME" -> s.homeShowing = true
                "BACK" -> s.homeShowing = false
            }
        }
        pushAll()
    }

    companion object {
        const val POINTER_PATH = "/resources/fake/netinput.pointer.sock"
        private val ON_STATES = setOf("Active", "Screen Off", "Screen Saver")

        val apps: List<Map<String, Any>> = listOf(
            mapOf("id" to "netflix", "title" to "Netflix", "bgColor" to "#000000"),
            mapOf("id" to "youtube.leanback.v4", "title" to "YouTube", "bgColor" to "#282828"),
            mapOf("id" to "amazon", "title" to "Prime Video", "bgColor" to "#1A242F"),
            mapOf("id" to "com.webos.app.browser", "title" to "Web Browser", "systemApp" to true),
            mapOf("id" to "spotify-beehive", "title" to "Spotify", "bgColor" to "#121212"),
            mapOf("id" to "com.webos.app.livetv", "title" to "Live TV", "systemApp" to true),
            mapOf("id" to "com.webos.app.photovideo", "title" to "Photo & Video", "systemApp" to true),
            mapOf("id" to "com.webos.app.music", "title" to "Music", "systemApp" to true),
        )

        val inputs: List<Map<String, Any>> = listOf(
            mapOf("id" to "HDMI_1", "label" to "HDMI 1", "connected" to true, "appId" to "com.webos.app.hdmi1"),
            mapOf("id" to "HDMI_2", "label" to "HDMI 2", "connected" to false, "appId" to "com.webos.app.hdmi2"),
            mapOf("id" to "HDMI_3", "label" to "PlayStation", "connected" to true, "appId" to "com.webos.app.hdmi3"),
            mapOf("id" to "AV_1", "label" to "AV", "connected" to false, "appId" to "com.webos.app.externalinput.av1"),
        )
    }
}
