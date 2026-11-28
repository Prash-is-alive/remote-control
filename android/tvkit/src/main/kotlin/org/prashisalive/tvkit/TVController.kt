package org.prashisalive.tvkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.util.logging.Logger

data class TVConfiguration(
    val host: String,
    val mac: String? = null,
    val port: Int = 3001,
    val secure: Boolean = true,
)

/** Timing constants (backend `StatusHub` and `LGWebOSTV`). Tests shorten them. */
data class TVTiming(
    val reconnectMinMillis: Long = 5_000,
    val reconnectMaxMillis: Long = 30_000,
    /** After Wake-on-LAN, retry this often for [wakingForMillis], so the TV shows up as soon as it's on. */
    val wakingIntervalMillis: Long = 2_000,
    val wakingForMillis: Long = 60_000,
    /** How long the TV takes to shut down and leave the network. */
    val powerOffGraceMillis: Long = 20_000,
    /** How long to wait for a power-state answer before assuming "off". */
    val powerProbeTimeoutMillis: Long = 2_000,
    val ssap: (SSAPConfiguration) -> SSAPConfiguration = { it },
)

/**
 * High-level TV control (port of `TVController.swift` / `backend/tv/client.py` + `services/status.py`).
 *
 * Owns the SSAP connection and the pointer socket, keeps the live [status], and runs the reconnect loop while
 * the app is in the foreground ([startMaintaining] / [stopMaintaining]).
 */
class TVController(
    private val store: PairingStore,
    private val connector: WebSocketConnector = OkHttpWebSocketConnector(),
    private val waker: WakeOnLANSending = UDPWakeOnLANSender(),
    private val timing: TVTiming = TVTiming(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: MonotonicClock = MonotonicClock.System,
    /** Asked before every connection; false means "Android blocked the LAN" (local network permission). */
    private val localNetworkAllowed: () -> Boolean = { true },
) {
    private val confined = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)
    private val log = Logger.getLogger("TVKit.controller")

    private val statusFlow = MutableStateFlow(TVStatus())

    /** Live status, updated on every change. */
    val status: StateFlow<TVStatus> = statusFlow.asStateFlow()

    private var configuration: TVConfiguration? = null
    private var connection: SSAPConnection? = null
    private var pointer: PointerSocket? = null
    private var icons: IconLoader? = null
    private var eventsJob: Job? = null
    private var maintainJob: Job? = null
    @Volatile private var kicked = false
    private var wakingUntil: Long? = null
    private val names = HashMap<String, String>()
    private val iconURLs = HashMap<String, String?>()

    private var state: TVStatus
        get() = statusFlow.value
        set(value) {
            statusFlow.value = value
        }

    private suspend fun <T> confined(block: suspend CoroutineScope.() -> T): T = withContext(confined, block)

    suspend fun currentConfiguration(): TVConfiguration? = confined { configuration }

    /** A connector that reports a blocked LAN as its own error instead of a timeout. */
    private val guardedConnector = object : WebSocketConnector {
        override suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport {
            if (!localNetworkAllowed()) throw SocketFailure(TVError.LocalNetworkDenied, "local network permission is off")
            return connector.connect(url, trust, timeoutMillis)
        }
    }

    // Configuration

    /** Points the controller at a TV (or at nothing). Changing the host drops the old connection. */
    suspend fun configure(newConfiguration: TVConfiguration?) = confined {
        val old = configuration
        if (old != null && newConfiguration != null && old.host == newConfiguration.host &&
            old.port == newConfiguration.port && old.secure == newConfiguration.secure
        ) {
            configuration = newConfiguration // only the MAC changed
            return@confined
        }
        eventsJob?.cancel()
        pointer?.close()
        connection?.shutdown()
        configuration = newConfiguration
        names.clear()
        iconURLs.clear()
        state = TVStatus()
        connection = null
        pointer = null
        icons = null
        if (newConfiguration == null) return@confined

        val ssap = timing.ssap(SSAPConfiguration(newConfiguration.host, newConfiguration.port, newConfiguration.secure))
        val conn = SSAPConnection(ssap, guardedConnector, store, dispatcher, clock)
        connection = conn
        pointer = PointerSocket(
            guardedConnector,
            socketURL = {
                pointerSocketURL(
                    conn.request("com.webos.service.networkinput/getPointerInputSocket"),
                    newConfiguration.port, newConfiguration.secure,
                )
            },
            trust = { conn.currentTrust() },
            dispatcher = dispatcher,
        )
        icons = IconLoader(conn.currentTrust())
        conn.subscribe("audio/getVolume")
        conn.subscribe(Foreground.URI, Foreground.payload)
        conn.subscribe(SSAPConnection.POWER_STATE_URI)
        state = state.copy(configured = true, paired = conn.isPaired())
        eventsJob = scope.launch { conn.events.collect { handle(it, conn) } }
        kick()
    }

    private fun requireConnection(): SSAPConnection = connection ?: throw TVError.NotConfigured

    // Events

    private suspend fun handle(event: SSAPEvent, source: SSAPConnection) {
        if (source !== connection) return
        when (event) {
            SSAPEvent.Connected -> {
                state = state.copy(connected = true, lastError = null, awaitingAllow = false, paired = true)
                icons = IconLoader(source.currentTrust())
                scope.launch { learnMAC(source) }
                scope.launch { pointer?.prewarm() } // first button press without a handshake wait
            }
            is SSAPEvent.Disconnected -> {
                pointer?.close() // its address changes every session
                val reason = event.reason
                state = state.copy(
                    connected = false, lastError = reason, awaitingAllow = false,
                    power = if (reason.meansTVIsOff || reason == TVError.ConnectionLost) TVPower.Off else state.power,
                    appID = null, appTitle = null,
                )
            }
            SSAPEvent.PairingPrompt -> state = state.copy(awaitingAllow = true)
            SSAPEvent.Paired -> state = state.copy(paired = true)
            SSAPEvent.Unpaired -> state = state.copy(paired = false)
            is SSAPEvent.Subscription -> when (event.uri) {
                "audio/getVolume" -> state = state.applyingVolume(event.payload)
                SSAPConnection.POWER_STATE_URI -> state = state.applyingPower(event.payload)
                Foreground.URI -> applyForeground(event.payload)
            }
        }
    }

    private suspend fun applyForeground(payload: JsonElement) {
        val appID = Foreground.appID(payload)
        state = state.copy(appID = appID, appTitle = appID?.let(::cachedName))
        if (appID != null && state.appTitle == null) {
            scope.launch {
                val title = appName(appID)
                if (state.appID == appID) state = state.copy(appTitle = title)
            }
        }
    }

    private fun cachedName(appID: String): String? = if (appID == Foreground.HOME_APP_ID) "Home screen" else names[appID]

    /** Display name for an appId (app or input). Loads the lists once if needed. */
    suspend fun appName(appID: String): String? = confined {
        cachedName(appID)?.let { return@confined it }
        if (runCatching { listApps() }.isSuccess) names[appID]?.let { return@confined it }
        runCatching { listInputs() }
        names[appID]
    }

    /** Reads the TV's own MAC addresses, so Wake-on-LAN works without typing one in. */
    private suspend fun learnMAC(source: SSAPConnection) {
        val info = try {
            source.request("com.webos.service.connectionmanager/getinfo")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return
        }
        val wiredMAC = info["wiredInfo"]["macAddress"].stringValue?.let(WakeOnLAN::normalizedMAC)
        val wifiMAC = info["wifiInfo"]["macAddress"].stringValue?.let(WakeOnLAN::normalizedMAC)
        var wiredState = info["wiredInfo"]["state"].stringValue
        var wifiState = info["wifiInfo"]["state"].stringValue
        if (wiredState == null && wifiState == null) {
            runCatching { source.request("com.webos.service.connectionmanager/getStatus") }.getOrNull()?.let {
                wiredState = it["wired"]["state"].stringValue
                wifiState = it["wifi"]["state"].stringValue
            }
        }
        // The firmware's device_id is the MAC of the interface it identifies itself by (wired on a wired TV).
        val deviceID = runCatching { source.request("com.webos.service.update/getCurrentSWInformation") }.getOrNull()
            ?.get("device_id").stringValue?.let(WakeOnLAN::normalizedMAC)
        val macs = orderMACs(wiredMAC, wifiMAC, wiredState, wifiState, deviceID)
        if (macs.isNotEmpty() && macs != state.reportedMACs) {
            state = state.copy(reportedMACs = macs, reportedMAC = macs.first())
        }
    }

    /** Every MAC Wake-on-LAN will use: the configured one, then the ones the TV reported. */
    suspend fun wakeMACs(): List<String> = confined { currentWakeMACs() }

    private fun currentWakeMACs(): List<String> =
        (listOfNotNull(configuration?.mac) + state.reportedMACs).mapNotNull(WakeOnLAN::normalizedMAC).distinct()

    // Reconnect loop

    /** Keeps the connection alive while the app is in the foreground. Never shows a pairing prompt on its own. */
    fun startMaintaining() {
        kick()
        scope.launch {
            if (maintainJob == null) maintainJob = scope.launch { maintain() }
        }
    }

    /** Stops the loop and closes the sockets cleanly (app going to the background). */
    suspend fun stopMaintaining() = confined {
        maintainJob?.cancel()
        maintainJob = null
        pointer?.close()
        connection?.disconnect(TVError.ConnectionLost)
        if (state.connected) state = state.copy(connected = false, appID = null, appTitle = null)
    }

    /** Connect now instead of waiting for the next retry. */
    fun kick() {
        kicked = true
    }

    private suspend fun maintain() {
        var delayMillis = timing.reconnectMinMillis
        while (true) {
            val conn = connection
            if (conn != null) {
                if (conn.isConnected()) {
                    delayMillis = timing.reconnectMinMillis
                } else if (conn.isPaired() && !conn.isHolding()) {
                    try {
                        conn.connect()
                        delayMillis = timing.reconnectMinMillis
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        val failure = TVError.from(e)
                        if (conn === connection) {
                            state = state.copy(
                                lastError = failure,
                                power = if (failure.meansTVIsOff) TVPower.Off else state.power,
                                paired = if (failure == TVError.NotPaired) false else state.paired,
                            )
                        }
                        delayMillis = minOf(delayMillis * 2, timing.reconnectMaxMillis)
                    }
                }
            }
            val waking = wakingUntil?.let { clock.nowMillis() < it } ?: false
            nap(if (waking) timing.wakingIntervalMillis else delayMillis)
        }
    }

    /** Sleeps for [millis], or less if [kick] is called. */
    private suspend fun nap(millis: Long) {
        val deadline = clock.nowMillis() + millis
        val slice = minOf(millis, 200)
        while (!kicked && clock.nowMillis() < deadline) delay(slice)
        kicked = false
    }

    // Pairing

    suspend fun pair() = confined {
        requireConnection().pair()
        state = state.copy(paired = true)
    }

    suspend fun unpair() = confined {
        pointer?.close()
        connection?.unpair()
        state = TVStatus(configured = configuration != null)
    }

    suspend fun trustNewCertificate() = confined {
        connection?.trustNewCertificate()
        if (state.lastError == TVError.CertificateChanged) state = state.copy(lastError = null)
        kick()
    }

    /** Connects now (Reconnect button, app returning to the foreground). */
    suspend fun reconnect() = confined {
        kick()
        requireConnection().connect()
    }

    // Requests

    suspend fun request(uri: String, payload: JsonElement? = null, timeoutMillis: Long? = null): JsonElement =
        confined { requireConnection() }.request(uri, payload, timeoutMillis)

    // Power and screen

    suspend fun powerState(timeoutMillis: Long? = null): String? =
        request(SSAPConnection.POWER_STATE_URI, timeoutMillis = timeoutMillis)["state"].stringValue

    data class PowerToggle(val turningOn: Boolean, val wake: WakeReport?)

    /**
     * Turn off if on (or screen off), otherwise wake. Only a clear "on" answer counts as on: a TV that doesn't
     * answer within the probe timeout is off or shutting down, and waking a TV that is already on is harmless.
     */
    suspend fun togglePower(): PowerToggle = confined {
        val conn = requireConnection()
        if (conn.isHolding()) { // pressed again right after turning off
            conn.releaseHold()
            return@confined PowerToggle(true, wake())
        }
        var powerState: String? = null
        if (runCatching { conn.connect() }.isSuccess) {
            powerState = runCatching {
                conn.request(SSAPConnection.POWER_STATE_URI, timeoutMillis = timing.powerProbeTimeoutMillis)["state"].stringValue
            }.getOrNull()
        }
        if (powerState != null && (powerState in PowerStates.screenOn || powerState in PowerStates.screenOff)) {
            powerOff()
            return@confined PowerToggle(false, null)
        }
        if (conn.isConnected()) conn.disconnect(TVError.Unreachable) // stale socket from before the TV went off
        PowerToggle(true, wake())
    }

    suspend fun powerOff() = confined {
        val conn = requireConnection()
        conn.request("system/turnOff")
        // The TV keeps answering for a few seconds, then vanishes without closing the socket: drop the
        // connection now and don't reconnect until it has really gone.
        conn.holdOff(timing.powerOffGraceMillis)
        conn.disconnect(TVError.TurningOff)
        state = state.copy(connected = false, power = TVPower.Off, appID = null, appTitle = null)
    }

    /** Sends the Wake-on-LAN packet to every known MAC and polls for the TV for a minute. */
    suspend fun wake(): WakeReport = confined {
        val config = configuration ?: throw TVError.NotConfigured
        val macs = currentWakeMACs()
        if (macs.isEmpty()) throw TVError.NoMACAddress
        var report = WakeReport()
        var firstError: Throwable? = null
        withContext(Dispatchers.IO) {
            for (mac in macs) {
                try {
                    report += waker.wake(mac, config.host)
                } catch (e: Throwable) {
                    if (firstError == null) firstError = e
                }
            }
        }
        if (report.attempts.isEmpty()) firstError?.let { throw it }
        log.info("Sent Wake-on-LAN to ${macs.size} MAC(s) (unicast: ${report.unicastSent}, broadcast: ${report.broadcastSent})")
        wakingUntil = clock.nowMillis() + timing.wakingForMillis
        kick()
        report
    }

    /**
     * Picture on or off; sound keeps playing while it's off. The TV answers "500 Application error" when asked for
     * the state it's already in, so only send a request that changes something.
     */
    suspend fun setScreen(on: Boolean) {
        val current = runCatching { powerState() }.getOrNull()
        if (current != null && (if (on) current in PowerStates.screenOn else current in PowerStates.screenOff)) return
        request("com.webos.service.tvpower/power/" + if (on) "turnOnScreen" else "turnOffScreen")
    }

    // Volume, buttons, pointer

    suspend fun setVolume(level: Int) {
        request("audio/setVolume", obj("volume" to level.coerceIn(0, 100)))
    }

    suspend fun send(message: PointerMessage) {
        val p = confined { pointer } ?: throw TVError.NotConfigured
        p.send(message)
    }

    suspend fun press(button: RemoteButton) = send(PointerMessage.Button(button))

    /** Recent pointer-socket events, for Run diagnosis. */
    suspend fun pointerEvents(): List<String> = confined { pointer }?.events().orEmpty()

    // Keyboard (the TV's focused text field)

    suspend fun insertText(text: String) {
        request("com.webos.service.ime/insertText", obj("text" to text, "replace" to 0))
    }

    suspend fun deleteCharacters(count: Int) {
        request("com.webos.service.ime/deleteCharacters", obj("count" to count.coerceIn(0, 500)))
    }

    suspend fun sendEnter() {
        request("com.webos.service.ime/sendEnterKey")
    }

    /** A live-typing edit, applied in order: delete, insert, Enter. */
    suspend fun apply(edit: KeyboardEdit, enter: Boolean = false) {
        if (edit.delete > 0) deleteCharacters(edit.delete)
        if (edit.insert.isNotEmpty()) insertText(edit.insert)
        if (enter) sendEnter()
    }

    /** Shows a short message in the corner of the TV screen. */
    suspend fun showToast(message: String) {
        val text = message.trim()
        if (text.isEmpty()) throw TVError.InvalidInput("Type a message first")
        request("system.notifications/createToast", obj("message" to text.take(TOAST_MAX_CHARACTERS)))
    }

    // Apps and inputs

    suspend fun listApps(): List<TVApp> {
        val apps = TVApp.list(request("com.webos.applicationManager/listLaunchPoints"))
        confined {
            for (app in apps) {
                names[app.id] = app.title
                iconURLs[app.id] = app.iconURL
            }
        }
        return apps
    }

    suspend fun foregroundAppID(): String? = Foreground.appID(request(Foreground.URI, Foreground.payload))

    suspend fun launch(appID: String, contentID: String? = null, params: JsonElement? = null) {
        val payload = linkedMapOf<String, Any?>("id" to appID)
        if (contentID != null) payload["contentId"] = contentID
        if (params != null) payload["params"] = params
        request("system.launcher/launch", json(payload))
    }

    /** Plays a pasted YouTube link. Returns the video id. */
    suspend fun playYouTube(link: String): String {
        val videoID = YouTubeLink.videoID(link) ?: throw TVError.InvalidInput("That doesn't look like a YouTube video link")
        launch(YouTubeLink.APP_ID, params = YouTubeLink.launchParams(videoID))
        return videoID
    }

    suspend fun listInputs(): List<TVInput> {
        val inputs = TVInput.list(request("tv/getExternalInputList"))
        confined {
            for (input in inputs) {
                iconURLs[input.id] = input.iconURL
                input.appID?.let { names[it] = input.label }
            }
        }
        return inputs
    }

    suspend fun switchInput(inputID: String) {
        request("tv/switchInput", obj("inputId" to inputID))
    }

    /** App or input icon. The TV serves them over self-signed HTTPS (or plain HTTP), see [IconLoader]. */
    suspend fun icon(itemID: String): ByteArray {
        if (confined { iconURLs[itemID] } == null) runCatching { listApps() }
        if (confined { iconURLs[itemID] } == null) runCatching { listInputs() }
        val (url, loader, config) = confined { Triple(iconURLs[itemID], icons, configuration) }
        if (url == null || loader == null) throw TVError.TV("No icon for $itemID")
        return loader.data(fillingMissingPort(url, config?.port, config?.secure ?: true))
    }

    // About TV

    suspend fun info(): TVInfo {
        val (conn, host, mac) = confined { Triple(requireConnection(), configuration?.host.orEmpty(), configuration?.mac ?: state.reportedMAC) }
        return TVInfo.gather(
            request = { uri, payload -> conn.request(uri, payload, 5_000) },
            ip = host, mac = mac,
            appName = { appName(it) },
        )
    }

    // TV-side sleep timer (experimental)

    /**
     * The TV's own sleep-timer setting, if it exposes one over SSAP. There is no documented API: this reads
     * `settings/getSystemSettings` (category `time`, key `sleepTimer`) and returns null when the TV doesn't report it.
     */
    suspend fun tvSleepTimerSetting(): JsonElement? {
        val reply = runCatching {
            request("settings/getSystemSettings", obj("category" to "time", "keys" to listOf("sleepTimer")), 3_000)
        }.getOrNull()
        return reply["settings"]["sleepTimer"]?.takeUnless { it is JsonNull }
    }

    /** Tries to set the TV's own sleep timer and confirms it by reading the value back. */
    suspend fun setTVSleepTimer(minutes: Int?): Boolean {
        if (tvSleepTimerSetting() == null) return false
        val value = json(minutes?.toString() ?: "off")
        try {
            request("settings/setSystemSettings", obj("category" to "time", "settings" to mapOf("sleepTimer" to value)), 3_000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.info("TV refused setSystemSettings sleepTimer: ${TVError.from(e).message}")
            return false
        }
        return tvSleepTimerSetting() == value
    }

    // Diagnosis

    /**
     * In-depth check of the TV side of the app, for Settings → Run diagnosis: configuration, reachability, the
     * main socket, security, the pointer socket, read-only features, AI/voice probe, Wake-on-LAN and discovery,
     * with timings. Changes nothing visible on the TV. Never includes the pairing key.
     */
    suspend fun runDiagnostics(): List<String> {
        val out = mutableListOf<String>()
        fun section(title: String) {
            out += ""
            out += "== $title"
        }
        fun add(line: String) {
            out += line
        }
        fun since(start: Long) = "${clock.nowMillis() - start} ms"
        fun short(fingerprint: String?) = fingerprint?.let { it.take(16) + "…" } ?: "none"
        fun js(value: JsonElement): String = TVJson.encodeSorted(value).let { if (it.length > 400) it.take(400) + "…" else it }
        fun describe(e: Throwable) = PointerSocket.detail(e)

        section("TV configuration and live status")
        val (config, conn) = confined { configuration to connection }
        if (config == null || conn == null) {
            add("No TV configured")
            return out
        }
        val s = state
        add("Host ${config.host}, port ${config.port}, ${if (config.secure) "wss" else "ws"}")
        add("MAC configured: ${config.mac ?: "none"}; reported by TV: ${s.reportedMACs.ifEmpty { listOf("none") }.joinToString(", ")} (first = connection in use)")
        add("Paired: ${conn.isPaired()}; connected: ${s.connected}; turning off: ${conn.isHolding()}")
        add("Power: ${s.power?.raw ?: "unknown"}; volume: ${s.volume ?: "?"}; muted: ${s.muted ?: "?"}")
        add("On screen: ${s.appID ?: "-"} (${s.appTitle ?: "-"})")
        add("Last error: ${s.lastError?.message ?: "none"}; reconnect loop running: ${confined { maintainJob != null }}")
        add("Local network allowed: ${localNetworkAllowed()}")

        section("Reachability")
        for (port in listOf(3000, 3001)) {
            val start = clock.nowMillis()
            val ok = TVDiscovery.isReachable(config.host, port, 2_000)
            add("TCP $port: ${if (ok) "reachable" else "unreachable"} in ${since(start)}")
        }

        section("Main socket (SSAP)")
        var mainOK = false
        try {
            val start = clock.nowMillis()
            conn.connect()
            add("Connected (${since(start)} including reuse)")
            mainOK = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            add("Connect FAILED: ${describe(e)}")
        }
        if (mainOK) {
            val probes = listOf(
                Triple("power state", SSAPConnection.POWER_STATE_URI, null),
                Triple("volume", "audio/getVolume", null),
                Triple("foreground app", Foreground.URI, Foreground.payload),
                Triple("system info", "system/getSystemInfo", null),
                Triple("software", "com.webos.service.update/getCurrentSWInformation", null),
                Triple("sound output", "audio/getSoundOutput", null),
            )
            for ((label, uri, payload) in probes) {
                val start = clock.nowMillis()
                try {
                    add("$label: OK ${since(start)} ${js(conn.request(uri, payload, 4_000))}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    add("$label: FAILED ${since(start)} ${describe(e)}")
                }
            }
        }

        section("Security")
        val trust = conn.currentTrust()
        add("Pinned certificate: ${short(trust.pinnedFingerprint)}")
        if (config.secure && mainOK) add("Main socket accepted the pinned certificate (a mismatch would have failed the connect)")

        section("Pointer socket (buttons, touchpad, arrows)")
        if (mainOK) {
            try {
                val start = clock.nowMillis()
                val reply = conn.request("com.webos.service.networkinput/getPointerInputSocket", null, 4_000)
                add("getPointerInputSocket: ${since(start)} ${js(reply)}")
                val given = reply["socketPath"].stringValue
                if (given != null && runCatching { java.net.URI(given).port }.getOrDefault(0) == -1) {
                    add("TV left out the port (webOS 4.x); filled in from the main socket")
                }
                val url = pointerSocketURL(reply, config.port, config.secure)
                add("Using ${PointerSocket.redacted(url)}")
                val probeTrust = conn.currentTrust()
                val openStart = clock.nowMillis()
                try {
                    val socket = guardedConnector.connect(url, probeTrust, 5_000)
                    add("Open: OK ${since(openStart)}")
                    try {
                        socket.send(PointerMessage.Move(0, 0).text)
                        add("Send zero move: OK")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        add("Send zero move: FAILED ${describe(e)}")
                    }
                    val outcome = withTimeoutOrNull(2_000) {
                        try {
                            "TV sent ${socket.receive()}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            "TV closed it: ${describe(e)}"
                        }
                    } ?: "still open after 2 s"
                    socket.close()
                    add("Keep-alive: $outcome")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    add("Open: FAILED ${since(openStart)} ${describe(e)}; pin mismatch: ${probeTrust.rejectedForPinMismatch}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                add("getPointerInputSocket FAILED: ${describe(e)}")
            }
            try {
                send(PointerMessage.Move(0, 0))
                add("App pointer path: OK")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                add("App pointer path: FAILED ${TVError.from(e).message}")
            }
        } else {
            add("Skipped: main socket not connected")
        }
        add("Recent pointer events:")
        val events = pointerEvents()
        if (events.isEmpty()) add("  none")
        events.forEach { add("  $it") }

        section("Features (read-only)")
        if (mainOK) {
            var apps = emptyList<TVApp>()
            var start = clock.nowMillis()
            try {
                apps = listApps()
                add("Apps: ${apps.size} (${apps.count { it.iconURL != null }} with icons) in ${since(start)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                add("Apps: FAILED ${describe(e)}")
            }
            start = clock.nowMillis()
            try {
                val inputs = listInputs()
                add("Inputs: ${inputs.joinToString(", ") { it.label + if (it.connected) "*" else "" }} in ${since(start)} (* = something plugged in)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                add("Inputs: FAILED ${describe(e)}")
            }
            apps.firstOrNull { it.iconURL != null }?.let { app ->
                val where = PointerSocket.redacted(fillingMissingPort(app.iconURL!!, config.port, config.secure))
                start = clock.nowMillis()
                try {
                    add("Icon ($where): ${icon(app.id).size} bytes in ${since(start)}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    add("Icon ($where): FAILED ${describe(e)}")
                }
            }
            start = clock.nowMillis()
            try {
                val info = info()
                add("About TV: ${info.sections.size} sections, ${info.sections.sumOf { it.items.size }} rows in ${since(start)}; ${if (info.errors.isEmpty()) "no failed sources" else "failed: " + info.errors.joinToString("; ")}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                add("About TV: FAILED ${describe(e)}")
            }
            val setting = tvSleepTimerSetting()
            add(
                if (setting != null) "TV sleep-timer setting readable: ${js(setting)} (a TV-side timer may work)"
                else "TV sleep-timer setting: not readable (the app runs the sleep timer itself)",
            )
        } else {
            add("Skipped: main socket not connected")
        }

        section("AI and voice features (read-only probe)")
        if (mainOK) probeAIFeatures(::add, ::js) else add("Skipped: main socket not connected")

        section("Wake-on-LAN")
        val macs = wakeMACs()
        if (macs.isEmpty()) {
            add("No valid MAC address: power-on can't work until the TV reports one or one is entered")
        } else {
            val netmask = WakeOnLAN.localNetmask(config.host)
            add("MACs woken: ${macs.joinToString(", ")}; phone on the TV's subnet: ${netmask != null} (netmask ${netmask ?: "none"})")
            withContext(Dispatchers.IO) {
                for (mac in macs) {
                    try {
                        val report = waker.wake(mac, config.host)
                        add("  $mac: " + report.attempts.joinToString("; ") {
                            "${if (it.isBroadcast) "broadcast" else "direct"} ${it.destination}:${it.port} ${it.error ?: "sent"}"
                        })
                    } catch (e: Throwable) {
                        add("  $mac: FAILED ${describe(e)}")
                    }
                }
            }
            add("\"sent\" means Android accepted the packet; power-on is only proven by trying it with the TV off.")
        }

        section("Discovery (SSDP + subnet scan)")
        val scanStart = clock.nowMillis()
        val found = mutableListOf<String>()
        try {
            withTimeoutOrNull(10_000) { TVDiscovery.discover(6_000).collect { found += "${it.name} @ ${it.host}" } }
            add("Found ${if (found.isEmpty()) "nothing" else found.joinToString(", ")} in ${since(scanStart)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            add("Scan FAILED: ${describe(e)}")
        }
        return out
    }

    /** What the TV says about AI picture/sound, voice assistants and ThinQ. Reads only. */
    private suspend fun probeAIFeatures(add: (String) -> Unit, js: (JsonElement) -> String) {
        // 1. Hardware/model flags.
        val configs = runCatching {
            request("config/getConfigs", obj("configNames" to listOf("tv.model.*", "tv.nyx.*", "tv.conti.*", "tv.hw.*")), 5_000)
        }.getOrNull()["configs"].objectValue.orEmpty()
        val lowerWords = listOf("voice", "thinq", "alexa", "google", "assistant", "speech", "recog", "mic", "magic", "aibrightness", "aipicture", "aisound")
        val flags = configs.filterKeys { key ->
            val lower = key.lowercase()
            val tail = key.substringAfterLast('.')
            lowerWords.any { it in lower } || "AI" in tail || tail.startsWith("ai") || "Ai" in tail
        }
        add("Model flags read: ${configs.size}; AI/voice related: ${flags.size}")
        flags.toSortedMap().forEach { (key, value) -> add("  $key = ${js(value)}") }

        // 2. Settings the TV answers for (one key per request, so an unknown key can't hide the others).
        val candidates = listOf(
            "picture" to listOf("ai_Picture", "aiPicture", "aiPicturePro", "ai_Brightness", "aiBrightness", "pictureMode", "superResolution", "smartPictureMode"),
            "sound" to listOf("soundMode", "smartSoundMode", "aiSound", "aiSoundPlus", "autoVolume"),
            "aiService" to listOf("aiPicture", "aiSound", "aiBrightness", "aiGenreSelection", "aiRecommendation"),
            "option" to listOf("aiRecommendation", "voiceRecognition", "magicNumber", "eStreamer", "homePromotion", "smartTip"),
            "general" to listOf("aiRecommendation", "voiceRecognition", "homeAutoLaunch"),
            "voiceControl" to listOf("voiceLanguage", "voiceRecognition"),
        )
        var answered = 0
        val unanswered = mutableListOf<String>()
        for ((category, keys) in candidates) {
            for (key in keys) {
                val reply = runCatching {
                    request("settings/getSystemSettings", obj("category" to category, "keys" to listOf(key)), 3_000)
                }.getOrNull()
                val value = reply["settings"][key]
                if (value != null && !value.isNull) {
                    answered++
                    add("  setting $category.$key = ${js(value)}")
                } else {
                    unanswered += "$category.$key"
                }
            }
        }
        add("Settings answered: $answered; not available: ${unanswered.joinToString(", ")}")

        // 3. Apps that look like voice or AI services.
        val words = listOf("voice", "alexa", "google", "assistant", "thinq", "ai", "recommend", "magic", "lg channels")
        runCatching { listApps() }.getOrNull()?.let { apps ->
            val related = apps.filter { app ->
                val text = "${app.id} ${app.title}".lowercase()
                words.any { word -> if (word == "ai") text.split(Regex("[^a-z]+")).contains("ai") else word in text }
            }
            add(if (related.isEmpty()) "Related apps: none" else "Related apps: " + related.joinToString(", ") { "${it.title} (${it.id})" })
        }
    }

    companion object {
        const val TOAST_MAX_CHARACTERS = 200

        /**
         * The TV's MACs, the one for the connection in use first: a "connected" state decides; otherwise the
         * firmware's device_id; otherwise wired (Wake-on-LAN over Ethernet is the common case).
         */
        fun orderMACs(wired: String?, wifi: String?, wiredState: String?, wifiState: String?, deviceID: String?): List<String> {
            val all = listOfNotNull(wired, wifi)
            val active = when {
                wiredState == "connected" && wired != null -> wired
                wifiState == "connected" && wifi != null -> wifi
                deviceID != null && deviceID in all -> deviceID
                else -> wired ?: wifi
            } ?: return emptyList()
            return listOf(active) + all.filter { it != active }
        }
    }
}

/** Runs [block] for every element concurrently; used by the app for parallel icon loads. */
suspend fun <T, R> List<T>.parallelMap(block: suspend (T) -> R): List<R> =
    kotlinx.coroutines.coroutineScope { map { async { block(it) } }.awaitAll() }
