package org.prashisalive.smartremote.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.prashisalive.smartremote.cast.CastController
import org.prashisalive.smartremote.support.AppSettings
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.HoldRepeat
import org.prashisalive.smartremote.support.NsdDiscovery
import org.prashisalive.tvkit.DiscoveredTV
import org.prashisalive.tvkit.KeyboardEdit
import org.prashisalive.tvkit.PairingStore
import org.prashisalive.tvkit.PointerMessage
import org.prashisalive.tvkit.RemoteButton
import org.prashisalive.tvkit.SleepTimer
import org.prashisalive.tvkit.TVApp
import org.prashisalive.tvkit.TVConfiguration
import org.prashisalive.tvkit.TVController
import org.prashisalive.tvkit.TVDiscovery
import org.prashisalive.tvkit.TVError
import org.prashisalive.tvkit.TVInput
import org.prashisalive.tvkit.TVPower
import org.prashisalive.tvkit.TVStatus
import org.prashisalive.tvkit.UDPWakeOnLANSender
import org.prashisalive.tvkit.WakeOnLAN
import org.prashisalive.tvkit.WakeOnLANSending
import org.prashisalive.tvkit.WakeReport
import org.prashisalive.tvkit.fake.FakeTV
import org.prashisalive.tvkit.OkHttpWebSocketConnector
import org.prashisalive.tvkit.TVTrust
import org.prashisalive.tvkit.WebSocketConnector
import org.prashisalive.tvkit.WebSocketTransport
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.truncate

enum class SheetRoute { Menu, Apps, Inputs, Numpad }

enum class MenuDestination { Keyboard, YouTube, LocalVideo, Message, Playback, Sleep, TVButtons, About, Settings }

/** The connection banner (port of `state/connection.js`): it never flickers between messages. */
sealed interface Banner {
    data object Connecting : Banner
    data class Failed(val text: String) : Banner
    /** Tappable, in the accent colour. */
    data class Action(val text: String) : Banner
    /** Tappable, in the danger colour. */
    data class Problem(val text: String) : Banner
}

data class ToastMessage(val text: String, val id: Long = SystemClock.uptimeMillis())

/**
 * App state and every user intent (port of `RemoteModel.swift`). App-scoped (it outlives activities and
 * rotation) and main-thread only. Screens read its Compose state and call its methods; it talks to [TVController].
 */
class RemoteModel(
    private val context: Context,
    val settings: AppSettings,
    store: PairingStore,
    private val scope: CoroutineScope,
) {
    private val waker = AppWaker()
    private val demoTV = FakeTV()
    private val connector = AppConnector(demoTV, settings)
    val controller = TVController(
        store = store,
        connector = connector,
        waker = waker,
        localNetworkAllowed = { settings.demoMode || hasLocalNetworkPermission(context) },
    )
    val pointer = PointerQueue(scope) { controller.send(it) }
    val cast = CastController(context, scope, { if (settings.demoMode) null else settings.tvHost }, { record(it) })
    private val log = "SmartRemote"

    var status by mutableStateOf(TVStatus())
        private set
    var toast by mutableStateOf<ToastMessage?>(null)
        private set
    var pairing by mutableStateOf(false)
        private set
    var pairingMessage by mutableStateOf<String?>(null)
        private set
    var sleepTimer by mutableStateOf(settings.sleepTimer)
        private set
    var failingSince by mutableStateOf<Long?>(null)
        private set
    var lastWake by mutableStateOf<WakeReport?>(null)
        private set

    /** The last pointer/button socket error, shown in the diagnosis. */
    var pointerError by mutableStateOf<String?>(null)
        private set
    var sheet by mutableStateOf<SheetRoute?>(null)
    var menuPath by mutableStateOf<List<MenuDestination>>(emptyList())
    var showSetup by mutableStateOf(!settings.isConfigured)

    /** True on Android 17+ until the user allows local network access (Nearby devices). */
    var localNetworkBlocked by mutableStateOf(!hasLocalNetworkPermission(context))
        private set

    /** Set by the activity: asks for the local network permission (or opens Settings once it's denied for good). */
    var requestLocalNetwork: () -> Unit = {}

    /** Set by the activity: asks for the notification permission (Android 13+). */
    var requestNotifications: () -> Unit = {}

    var localNetworkPermissionAsked: Boolean
        get() = settings.localNetworkAsked
        set(value) {
            settings.localNetworkAsked = value
        }

    private var statusJob: Job? = null
    private var sleepTicker: Job? = null
    private var toastJob: Job? = null
    private var keyboardChain: Job? = null
    private var lastPointerErrorAt = 0L
    private var started = false

    init {
        pointer.onError = ::pointerFailed
    }

    fun start() {
        if (started) return
        started = true
        statusJob = scope.launch { controller.status.collect(::apply) }
        scope.launch { applyConfiguration() }
    }

    // Status

    private fun apply(new: TVStatus) {
        val old = status
        if (old.connected != new.connected) {
            record(if (new.connected) "connected to the TV" else "disconnected: ${new.lastError?.message ?: "no reason"}")
        } else if (old.lastError != new.lastError && new.lastError != null) {
            record("error: ${new.lastError!!.message}")
        }
        if (old.power != new.power) record("power: ${new.power?.raw ?: "unknown"}")
        if (old.paired != new.paired) record(if (new.paired) "paired" else "not paired")
        if (old.awaitingAllow != new.awaitingAllow && new.awaitingAllow) record("TV showing the Allow prompt")
        status = new
        val settled = new.connected || new.tvIsOff || !new.configured || (new.configured && !new.paired) ||
            new.lastError == TVError.LocalNetworkDenied || new.lastError == TVError.CertificateChanged
        if (settled) failingSince = null else if (failingSince == null) failingSince = SystemClock.elapsedRealtime()

        // The TV told us its MAC: remember it for Wake-on-LAN if none was typed in, and correct an earlier
        // auto-filled one that turned out to be the other network card (Wi-Fi vs Ethernet).
        val saved = WakeOnLAN.normalizedMAC(settings.tvMAC)
        val autoFilledOther = saved?.let { it in new.reportedMACs && it != new.reportedMAC } ?: false
        val mac = new.reportedMAC
        if (mac != null && (settings.tvMAC.isEmpty() || autoFilledOther) && !settings.demoMode) {
            settings.tvMAC = mac
            scope.launch { applyConfiguration() }
        }
    }

    val tvIsOff: Boolean get() = status.tvIsOff
    val isLive: Boolean get() = status.connected && status.power != TVPower.Off

    /** The now-playing text (port of `state/status.js`). */
    val nowPlaying: String
        get() = when {
            !status.configured -> "No TV set up"
            !status.paired -> "Not paired with the TV"
            status.power == TVPower.Off -> TV_OFF_MESSAGE
            !status.connected -> if (failingSince == null) "TV not connected" else "Connecting…"
            else -> status.appTitle ?: if (status.appID == null) "Home screen" else "…"
        }

    /** [nowMillis] is `SystemClock.elapsedRealtime()`. */
    fun banner(nowMillis: Long): Banner? {
        if (!settings.isConfigured) return Banner.Action("Set up your TV · tap to start")
        if (localNetworkBlocked && !settings.demoMode || status.lastError == TVError.LocalNetworkDenied) {
            return Banner.Problem("Local network access is off · tap to allow")
        }
        if (status.configured && !status.paired && !pairing) return Banner.Action("Not paired with the TV · tap to pair")
        if (status.lastError == TVError.CertificateChanged) return Banner.Problem("The TV's certificate changed · tap to review")
        if (status.connected || status.tvIsOff) return null
        val since = failingSince ?: return null
        val elapsed = nowMillis - since
        if (elapsed >= GIVE_UP_AFTER_MILLIS) return Banner.Failed("Couldn't connect · tap to try again")
        return if (elapsed >= SHOW_SPINNER_AFTER_MILLIS) Banner.Connecting else null
    }

    /** Banner tap or Settings → Reconnect. */
    fun retry() {
        when {
            !settings.isConfigured -> showSetup = true
            (localNetworkBlocked && !settings.demoMode) || status.lastError == TVError.LocalNetworkDenied -> requestLocalNetwork()
            !status.paired || status.lastError == TVError.CertificateChanged -> openMenu(MenuDestination.Settings)
            else -> {
                failingSince = SystemClock.elapsedRealtime()
                scope.launch { runCatching { controller.reconnect() } }
            }
        }
    }

    /** The app's page in system Settings (permissions, notifications, battery). */
    fun openSystemSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun openMenu(destination: MenuDestination? = null) {
        menuPath = listOfNotNull(destination)
        sheet = SheetRoute.Menu
    }

    // Local network permission (Android 17+)

    fun onLocalNetworkPermissionResult() {
        val blocked = !hasLocalNetworkPermission(context)
        if (blocked == localNetworkBlocked) return
        localNetworkBlocked = blocked
        record(if (blocked) "local network permission denied" else "local network permission granted")
        if (!blocked) {
            controller.kick()
            scope.launch { runCatching { controller.reconnect() } }
        }
    }

    // Configuration

    suspend fun applyConfiguration() {
        val configuration = if (settings.demoMode) {
            DEMO_CONFIGURATION
        } else {
            val host = settings.tvHost.trim()
            if (AppSettings.isValidIPv4(host)) TVConfiguration(host, WakeOnLAN.normalizedMAC(settings.tvMAC)) else null
        }
        waker.demo = if (settings.demoMode) demoTV else null
        record("configured: ${configuration?.let { "${it.host}:${it.port}" } ?: "no TV"}")
        controller.configure(configuration)
        if (configuration != null) controller.startMaintaining()
    }

    /** Saves a TV address (setup screen, Settings) and connects to it. */
    fun setTV(host: String, mac: String? = null) {
        settings.demoMode = false
        settings.tvHost = host.trim()
        if (mac != null) settings.tvMAC = mac
        scope.launch { applyConfiguration() }
    }

    fun setDemoMode(on: Boolean) {
        settings.demoMode = on
        scope.launch { applyConfiguration() }
    }

    // Discovery

    val discovered = mutableStateListOf<DiscoveredTV>()
    var discovering by mutableStateOf(false)
        private set
    private var discoveryJob: Job? = null

    /** SSDP, the subnet scan and mDNS (`_airplay._tcp`) together, for about 8 s. */
    fun discover() {
        if (discovering) return
        if (localNetworkBlocked) {
            requestLocalNetwork()
            return
        }
        discovered.clear()
        discovering = true
        discoveryJob = scope.launch {
            try {
                withTimeoutOrNull(9_000) {
                    merge(TVDiscovery.discover(8_000), NsdDiscovery.airplay(context)).collect { tv ->
                        if (discovered.none { it.host == tv.host }) discovered += tv
                    }
                }
            } finally {
                discovering = false
            }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discovering = false
    }

    // Lifecycle

    fun onForeground() {
        record("app came to the foreground")
        onLocalNetworkPermissionResult()
        controller.startMaintaining()
        scope.launch { runCatching { controller.reconnect() } }
        checkSleepTimer()
        startSleepTicker()
    }

    /** Close the sockets cleanly rather than leave them to time out. */
    fun onBackground() {
        record("app went to the background")
        HoldRepeat.endAll()
        sleepTicker?.cancel()
        scope.launch { controller.stopMaintaining() }
    }

    // Feedback

    fun show(text: String) {
        record("message shown: $text")
        toast = ToastMessage(text)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2_400)
            toast = null
        }
    }

    private fun perform(success: String? = null, operation: suspend () -> Unit) {
        scope.launch {
            try {
                operation()
                success?.let(::show)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                show(TVError.from(e).message)
            }
        }
    }

    /** Explains instead of failing when the TV is known to be off. Returns true if it was. */
    private fun blockedByTVOff(): Boolean {
        if (!tvIsOff) return false
        show(TV_OFF_MESSAGE)
        return true
    }

    private fun pointerFailed(error: TVError) {
        pointerError = error.message
        record("button error: ${error.message}")
        val now = SystemClock.elapsedRealtime()
        if (now - lastPointerErrorAt < 3_000) return // one message, not one per touch move
        lastPointerErrorAt = now
        show(if (error.meansTVIsOff) TV_OFF_MESSAGE else error.message)
    }

    // Remote buttons and pointer

    fun press(button: RemoteButton) {
        Haptics.tap()
        if (blockedByTVOff()) return
        pointer.enqueue(PointerMessage.Button(button))
    }

    // Touchpad movement keeps the fractional remainder, so slow drags still move.
    private var moveX = 0f
    private var moveY = 0f
    private var scrollX = 0f
    private var scrollY = 0f
    private var lastPointerMove = 0L

    /** Pointer movement in TV pixels (already scaled by the pointer speed and acceleration). */
    fun addMove(dx: Float, dy: Float) {
        if (tvIsOff) return
        moveX += dx
        moveY += dy
        val x = truncate(moveX).toInt()
        val y = truncate(moveY).toInt()
        if (x == 0 && y == 0) return
        moveX -= x
        moveY -= y
        lastPointerMove = SystemClock.elapsedRealtime()
        pointer.enqueue(PointerMessage.Move(x, y))
    }

    /** Finger movement in dp; converted with the scroll speed and direction settings. */
    fun addScroll(dx: Float, dy: Float) {
        if (tvIsOff) return
        val k = 0.5f * settings.scrollSpeed * if (settings.naturalScrolling) -1 else 1
        scrollX += dx * k
        scrollY += dy * k
        val x = truncate(scrollX).toInt()
        val y = truncate(scrollY).toInt()
        if (x == 0 && y == 0) return
        scrollX -= x
        scrollY -= y
        pointer.enqueue(PointerMessage.Scroll(x, y))
    }

    /**
     * webOS hides its pointer after a few seconds without movement, and a tap would then click blind wherever it
     * was left. So the first tap after a pause only shows the pointer.
     */
    fun touchpadTap() {
        Haptics.tap()
        if (blockedByTVOff()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastPointerMove > POINTER_IDLE_MILLIS) {
            pointer.enqueue(PointerMessage.Move(1, 0), mergeable = false)
            pointer.enqueue(PointerMessage.Move(-1, 0), mergeable = false)
            lastPointerMove = now
            show("Pointer shown · tap again to click")
            return
        }
        pointer.enqueue(PointerMessage.Click) // after any pending movement: the queue keeps order
    }

    fun setVolume(level: Int) {
        if (tvIsOff) return
        scope.launch { runCatching { controller.setVolume(level) } }
    }

    /** The phone's volume buttons (when enabled in Settings). */
    fun volumeKey(up: Boolean) {
        if (tvIsOff || !status.connected) return
        Haptics.tick()
        pointer.enqueue(PointerMessage.Button(if (up) RemoteButton.VolumeUp else RemoteButton.VolumeDown))
    }

    // Power and screen

    fun togglePower() {
        Haptics.heavy()
        scope.launch {
            try {
                val result = controller.togglePower()
                lastWake = result.wake
                show(if (result.turningOn) "Wake signal sent" else "Turning the TV off")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                show(TVError.from(e).message)
            }
        }
    }

    fun setScreen(on: Boolean) {
        Haptics.tap()
        perform(if (on) "Screen on" else "Screen off · sound keeps playing") { controller.setScreen(on) }
    }

    // Diagnosis

    var diagnosing by mutableStateOf(false)
        private set

    /** Set when a report is ready: Settings offers to share it, then sets this back to null. */
    var diagnosisFile by mutableStateOf<File?>(null)
    private val activity = ArrayDeque<String>()

    fun record(event: String) {
        activity.addLast("${LocalTime.now().format(TIME)}  $event")
        while (activity.size > 100) activity.removeFirst()
        Log.i(log, event)
    }

    /**
     * Runs the full check and saves it to the app's files as `diagnostics.txt` (readable with
     * `adb shell run-as org.prashisalive.smartremote cat files/diagnostics.txt`), then offers to share it.
     */
    fun runDiagnosis() {
        if (diagnosing) return
        diagnosing = true
        Haptics.tap()
        record("diagnosis started")
        scope.launch {
            try {
                val lines = appReport().toMutableList()
                lines += controller.runDiagnostics()
                lines += cast.diagnostics()
                lines += ""
                lines += "== Recent app activity (newest last)"
                lines += if (activity.isEmpty()) listOf("none") else activity.map { "  $it" }
                val file = File(context.filesDir, "diagnostics.txt")
                withContext(Dispatchers.IO) { file.writeText(lines.joinToString("\n") + "\n") }
                diagnosisFile = file
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                show("Couldn't save the diagnosis")
            } finally {
                diagnosing = false
            }
        }
    }

    private fun appReport(): List<String> {
        val out = mutableListOf("Smart Remote diagnosis, ${OffsetDateTime.now()}")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        out += ""
        out += "== App and device"
        out += "App ${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else 0}), ${context.packageName}"
        out += "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) on ${Build.MANUFACTURER} ${Build.MODEL}; locale ${java.util.Locale.getDefault()}; time zone ${java.util.TimeZone.getDefault().id}"
        out += ""
        out += "== Settings"
        out += "TV address: ${if (settings.demoMode) "demo TV" else settings.tvHost.ifEmpty { "not set" }}; MAC: ${settings.tvMAC.ifEmpty { "not set" }}"
        out += "Pointer speed ${settings.pointerSpeed}, scroll speed ${settings.scrollSpeed}, natural scrolling ${settings.naturalScrolling}, left-handed ${settings.leftHanded}, haptics ${settings.haptics}, volume keys ${settings.volumeKeys}, page ${settings.page}"
        out += sleepTimer?.let {
            "Sleep timer: ${if (it.mode == SleepTimer.Mode.OnTV) "on the TV" else "in the app (alarm)"}, ${SleepTimer.format(it.remainingMillis(System.currentTimeMillis()))} left"
        } ?: "Sleep timer: off"
        out += "Notifications: ${if (SleepTimerAlarm.canNotify(context)) "allowed" else "not allowed"}"
        out += "Banner now: ${banner(SystemClock.elapsedRealtime()) ?: "none"}; now playing: $nowPlaying"
        pointerError?.let { out += "Last button error shown: $it" }
        lastWake?.let { out += "Last wake: direct ${if (it.unicastSent) "sent" else "failed"}, broadcast ${if (it.broadcastSent) "sent" else "failed"}" }
        out += ""
        out += "== Phone network"
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { nif ->
                nif.interfaceAddresses.filter { it.address is Inet4Address }.map { "${nif.name} ${it.address.hostAddress}/${it.networkPrefixLength}" }
            }
        } catch (_: Exception) {
            emptyList()
        }
        out += if (interfaces.isEmpty()) "No IPv4 network (Wi-Fi off?)" else interfaces.joinToString("; ")
        out += "Local network permission: ${if (Build.VERSION.SDK_INT >= 37) (if (localNetworkBlocked) "DENIED" else "granted") else "not needed before Android 17"}"
        return out
    }

    // Pairing

    fun pair() {
        if (pairing) return
        if (localNetworkBlocked && !settings.demoMode) {
            requestLocalNetwork()
            return
        }
        pairing = true
        pairingMessage = "Now choose Allow on the TV (you have 60 seconds)."
        Haptics.tap()
        scope.launch {
            try {
                controller.pair()
                pairingMessage = null
                Haptics.success()
                show("Paired with the TV")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pairingMessage = "${TVError.from(e).message}. Check the TV is on, then try again."
                Haptics.warning()
            } finally {
                pairing = false
            }
        }
    }

    fun unpair() {
        scope.launch {
            controller.unpair()
            pairingMessage = null
            show("Unpaired from the TV")
        }
    }

    fun trustNewCertificate() {
        scope.launch {
            controller.trustNewCertificate()
            runCatching { controller.reconnect() }
        }
    }

    // Keyboard, toast, YouTube

    /** Live typing. Edits go out in order, one chain. */
    fun sendKeyboard(edit: KeyboardEdit, enter: Boolean = false) {
        if (edit.isEmpty && !enter) return
        val previous = keyboardChain
        keyboardChain = scope.launch {
            previous?.join()
            try {
                controller.apply(edit, enter)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                show(TVError.from(e).message)
            }
        }
    }

    suspend fun sendMessage(text: String): Boolean = try {
        controller.showToast(text)
        Haptics.success()
        show("Shown on TV")
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        show(TVError.from(e).message)
        false
    }

    suspend fun playYouTube(link: String): Boolean = try {
        controller.playYouTube(link)
        Haptics.success()
        show("Playing on TV")
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        show(TVError.from(e).message)
        false
    }

    // Apps and inputs

    fun launch(app: TVApp) {
        Haptics.tap()
        perform("Opening ${app.title}") { controller.launch(app.id) }
        sheet = null
    }

    fun switchInput(input: TVInput) {
        Haptics.tap()
        perform("Switched to ${input.label}") { controller.switchInput(input.id) }
        sheet = null
    }

    // Sleep timer

    /**
     * Starts (or with null, stops) the sleep timer. The TV's own timer is tried first; otherwise an alarm turns the
     * TV off at the deadline even when the app is closed (see [SleepTimerAlarm]).
     */
    suspend fun setSleepTimer(minutes: Int?) {
        Haptics.tap()
        SleepTimerAlarm.cancel(context)
        if (minutes == null) {
            if (sleepTimer?.mode == SleepTimer.Mode.OnTV) controller.setTVSleepTimer(null)
            updateSleepTimer(null)
            show("Sleep timer off")
            return
        }
        val onTV = controller.setTVSleepTimer(minutes)
        val timer = SleepTimer.starting(minutes, if (onTV) SleepTimer.Mode.OnTV else SleepTimer.Mode.InApp, System.currentTimeMillis())
        updateSleepTimer(timer)
        if (!onTV) {
            SleepTimerAlarm.schedule(context, timer.endsAtMillis)
            if (!SleepTimerAlarm.canNotify(context)) requestNotifications()
        }
        show("TV turns off in ${SleepTimer.format(timer.remainingMillis(System.currentTimeMillis()))}")
    }

    private fun updateSleepTimer(timer: SleepTimer?) {
        sleepTimer = timer
        settings.sleepTimer = timer
    }

    private fun startSleepTicker() {
        sleepTicker?.cancel()
        sleepTicker = scope.launch {
            while (isActive) {
                delay(1_000)
                checkSleepTimer()
            }
        }
    }

    fun checkSleepTimer() {
        // The alarm may have handled it while the app was closed.
        if (sleepTimer != settings.sleepTimer) sleepTimer = settings.sleepTimer
        val timer = sleepTimer ?: return
        when (timer.check(System.currentTimeMillis())) {
            SleepTimer.Due.NotYet -> return
            SleepTimer.Due.TurnOff -> {
                updateSleepTimer(null)
                SleepTimerAlarm.cancel(context)
                perform("Sleep timer: turning the TV off") { controller.powerOff() }
            }
            SleepTimer.Due.Expired, SleepTimer.Due.HandledByTV -> updateSleepTimer(null)
        }
    }

    companion object {
        const val TV_OFF_MESSAGE = "The TV is off · press power to turn it on"
        const val SHOW_SPINNER_AFTER_MILLIS = 700L
        const val GIVE_UP_AFTER_MILLIS = 8_000L
        const val POINTER_IDLE_MILLIS = 5_000L
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")

        const val DEMO_HOST = "demo.tv"
        val DEMO_CONFIGURATION = TVConfiguration(host = DEMO_HOST, mac = "aa:bb:cc:00:11:23", port = 3001, secure = false)

        const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** Android 16 and older grant LAN access with INTERNET; 17+ needs ACCESS_LOCAL_NETWORK. */
        fun hasLocalNetworkPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < 37 ||
                ContextCompat.checkSelfPermission(context, ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }
}

/** Real sockets, or the in-process demo TV for its made-up host. */
private class AppConnector(private val demo: FakeTV, private val settings: AppSettings) : WebSocketConnector {
    private val real = OkHttpWebSocketConnector()

    override suspend fun connect(url: String, trust: TVTrust, timeoutMillis: Long): WebSocketTransport =
        if (settings.demoMode && url.contains("://${RemoteModel.DEMO_HOST}")) demo.connect(url, trust, timeoutMillis)
        else real.connect(url, trust, timeoutMillis)
}

/** Wake-on-LAN for the app: real UDP packets, or the demo TV's power switch in demo mode. */
private class AppWaker : WakeOnLANSending {
    @Volatile var demo: FakeTV? = null
    private val udp = UDPWakeOnLANSender()

    override fun wake(mac: String, tvIP: String): WakeReport {
        demo?.let {
            it.wake()
            return WakeReport(listOf(WakeReport.Attempt(tvIP, 9, false, null)))
        }
        return udp.wake(mac, tvIP)
    }
}
