package org.prashisalive.tvkit.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InterruptedIOException
import java.net.InetAddress

enum class CastPhase {
    Idle, Connecting, Loading, Playing, Paused, Buffering, Ended, Stopped, Failed;

    /** A session is open: the server runs and the controls work. */
    val isActive get() = this == Connecting || this == Loading || this == Playing || this == Paused || this == Buffering
}

data class CastState(
    val phase: CastPhase = CastPhase.Idle,
    val title: String? = null,
    val rendererName: String? = null,
    val positionMillis: Long = 0,
    val durationMillis: Long? = null,
    /** Why it stopped or failed, in words for the user. */
    val message: String? = null,
)

/** How the phone reaches the TV: the TV's address and the phone's own address on that network. */
fun interface LocalAddressFinder {
    fun addressFacing(tvHost: String): InetAddress?
}

/**
 * Plays one file from the phone on the TV, BubbleUPnP style, and keeps its state in [state]:
 *
 * 1. find the TV's DLNA renderer (SSDP; its port changes whenever the TV restarts),
 * 2. serve the file from [MediaHttpServer] on the phone's Wi-Fi address,
 * 3. `Stop` whatever the TV's player still holds (otherwise LG answers `701 Transition not available`),
 * 4. `SetAVTransportURI` with DIDL-Lite metadata, then `Play` (which LG answers only once it has buffered),
 * 5. poll `GetTransportInfo` + `GetPositionInfo` every second for the controls' state and position.
 *
 * Pause, seek and stop are SOAP calls on the same renderer. Every step goes into [log] for the diagnosis.
 */
class CastSession(
    private val scope: CoroutineScope,
    private val addresses: LocalAddressFinder,
    private val finder: suspend (host: String, log: (String) -> Unit) -> DlnaRenderer? = { host, log -> DlnaRenderer.find(host, log = log) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val pollMillis: Long = 1_000,
    private val loadTimeoutMillis: Long = 30_000,
) {
    private val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state.asStateFlow()

    private var job: Job? = null
    private var renderer: DlnaRenderer? = null
    private var rendererHost: String? = null
    private var server: MediaHttpServer? = null
    private var currentURL: String? = null
    private var seekHoldUntil = 0L
    private var attemptStart = 0L
    private var attempts = 0

    private val lines = ArrayDeque<String>()

    /** Recent attempts, newest last, with timings relative to each attempt's start. */
    fun log(): List<String> = synchronized(lines) { lines.toList() }

    private fun note(tag: String, text: String) = synchronized(lines) {
        lines.addLast("  +${clock() - attemptStart} ms [$tag] $text")
        while (lines.size > 300) lines.removeFirst()
    }

    /** The renderer found last, for the diagnosis. */
    fun knownRenderer(): DlnaRenderer? = renderer

    fun play(tvHost: String, source: MediaSource) {
        val previous = job
        job = scope.launch {
            previous?.cancel()
            previous?.join()
            closeServer()
            attempts++
            attemptStart = clock()
            synchronized(lines) { lines.addLast("Attempt $attempts: ${source.title} (${source.mimeType}, ${source.size} bytes, duration ${source.durationMillis?.let(DlnaTime::short) ?: "unknown"})") }
            _state.value = CastState(CastPhase.Connecting, source.title, durationMillis = source.durationMillis)
            try {
                run(tvHost, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                note("Failure", "${e.javaClass.simpleName}: ${e.message}")
                fail(friendly(e))
            }
        }
    }

    private suspend fun run(tvHost: String, source: MediaSource) {
        val tv = locate(tvHost) ?: return fail("The TV's media player didn't answer. Check that the TV is on and on the same Wi-Fi.")
        _state.update { it.copy(rendererName = tv.description.friendlyName) }

        val local = addresses.addressFacing(tvHost)
            ?: return fail("This phone isn't on the TV's Wi-Fi network.")
        val http = MediaHttpServer(local) { request ->
            note("HTTP", "${request.method} range=${request.range ?: "none"} → ${request.status}, ${request.bytes} bytes, ${request.outcome}; ${request.userAgent?.take(60) ?: "no agent"}")
        }
        http.start()
        server = http
        val url = http.url(local.hostAddress, http.register(source))
        currentURL = url
        note("Server", "Serving at http://${local.hostAddress}:${http.port}/…")

        // 3. Clear the TV's previous session.
        try {
            tv.stop()
            note("SOAP", "Stop OK (clears the TV's previous session)")
        } catch (e: UpnpException) {
            note("SOAP", "Stop: ${e.message} (nothing to stop)")
        }

        // 4. Load and play.
        _state.update { it.copy(phase = CastPhase.Loading) }
        val metadata = Didl.item(source.title, url, source.mimeType, source.size, source.durationMillis)
        var loaded = false
        for (attempt in 1..3) {
            try {
                tv.setURI(url, metadata)
                note("SOAP", "SetAVTransportURI OK")
                loaded = true
                break
            } catch (e: UpnpException) {
                note("SOAP", "SetAVTransportURI: ${e.message}")
                if (!e.isTransitionNotAvailable || attempt == 3) throw e
                runCatching { tv.stop() }
                delay(1_500)
            }
        }
        if (!loaded) return
        try {
            tv.play()
            note("SOAP", "Play OK")
        } catch (e: InterruptedIOException) {
            note("SOAP", "Play: no answer yet (the TV is still buffering); watching its state")
        } catch (e: UpnpException) {
            note("SOAP", "Play: ${e.message}; watching its state")
        }
        poll(tv, source, url)
    }

    private suspend fun locate(host: String): DlnaRenderer? {
        renderer?.takeIf { rendererHost == host }?.let { cached ->
            try {
                cached.transportInfo(2_000)
                note("Discovery", "Renderer at ${cached.description.location} still answers")
                return cached
            } catch (e: Exception) {
                note("Discovery", "Cached renderer gone (${e.javaClass.simpleName}); searching again")
            }
        }
        note("Discovery", "SSDP search for the TV's AVTransport")
        val found = finder(host) { note("SSDP", it) }
        renderer = found
        rendererHost = host
        if (found != null) note("Discovery", "Found ${found.description.friendlyName} at ${found.description.location}")
        return found
    }

    private suspend fun poll(tv: DlnaRenderer, source: MediaSource, url: String) {
        val loadStart = clock()
        var played = false
        var failures = 0
        var lastState = ""
        while (scope.isActive) {
            delay(pollMillis)
            val transport: TransportInfo
            val position: PositionInfo
            try {
                transport = tv.transportInfo()
                position = tv.positionInfo()
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                note("Poll", "failed ($failures): ${e.javaClass.simpleName}: ${e.message}")
                if (failures >= 8) return fail("Lost contact with the TV.")
                continue
            }
            if (transport.state != lastState) {
                note("TV", "state ${transport.state} (${transport.status}), at ${position.positionMillis?.let(DlnaTime::short)}/${position.durationMillis?.let(DlnaTime::short)}")
                lastState = transport.state
            }
            val track = position.trackURI.orEmpty()
            if (played && track.isNotEmpty() && track != url) {
                note("TV", "now playing something else: $track")
                return finish(CastPhase.Stopped, "Something else is playing on the TV now.")
            }
            val duration = position.durationMillis?.takeIf { it > 0 } ?: source.durationMillis
            val now = clock()
            val shownPosition = if (now < seekHoldUntil) _state.value.positionMillis else position.positionMillis ?: _state.value.positionMillis
            val phase = when (transport.state.uppercase()) {
                "PLAYING" -> CastPhase.Playing.also { played = true }
                "PAUSED_PLAYBACK", "PAUSED" -> CastPhase.Paused.also { played = true }
                "TRANSITIONING", "LG_TRANSITIONING" -> if (played) CastPhase.Buffering else CastPhase.Loading
                "STOPPED", "NO_MEDIA_PRESENT" -> {
                    if (played) {
                        val last = _state.value
                        val nearEnd = last.durationMillis?.let { last.positionMillis >= it - 5_000 } ?: false
                        return if (nearEnd) finish(CastPhase.Ended, "Finished.") else finish(CastPhase.Stopped, "Stopped on the TV.")
                    }
                    if (now - loadStart > loadTimeoutMillis) {
                        return fail("The TV didn't start this video. Its codecs may not be supported (see Run diagnosis).")
                    }
                    CastPhase.Loading
                }
                else -> _state.value.phase
            }
            if (transport.status?.uppercase() == "ERROR_OCCURRED") return fail("The TV reported a playback error.")
            if (!played && phase == CastPhase.Loading && now - loadStart > loadTimeoutMillis) {
                return fail("The TV is taking too long to start this video.")
            }
            _state.update { it.copy(phase = phase, positionMillis = shownPosition, durationMillis = duration, message = null) }
        }
    }

    // Controls

    fun togglePause() {
        val tv = renderer ?: return
        val current = _state.value.phase
        if (!current.isActive) return
        scope.launch {
            try {
                if (current == CastPhase.Paused) {
                    _state.update { it.copy(phase = CastPhase.Playing) }
                    tv.play(8_000)
                    note("SOAP", "Play (resume) OK")
                } else {
                    _state.update { it.copy(phase = CastPhase.Paused) }
                    tv.pause()
                    note("SOAP", "Pause OK")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("SOAP", "Play/Pause: ${e.javaClass.simpleName}: ${e.message}")
                _state.update { it.copy(phase = current) }
            }
        }
    }

    fun seekTo(millis: Long) {
        val tv = renderer ?: return
        val s = _state.value
        if (!s.phase.isActive) return
        val target = millis.coerceIn(0, (s.durationMillis ?: Long.MAX_VALUE).let { (it - 1_000).coerceAtLeast(0) })
        _state.update { it.copy(positionMillis = target) }
        seekHoldUntil = clock() + 2_500
        scope.launch {
            try {
                tv.seek(target)
                note("SOAP", "Seek to ${DlnaTime.format(target)} OK")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("SOAP", "Seek to ${DlnaTime.format(target)}: ${e.javaClass.simpleName}: ${e.message}")
                seekHoldUntil = 0
            }
        }
    }

    fun seekBy(deltaMillis: Long) = seekTo(_state.value.positionMillis + deltaMillis)

    /** Stops playback on the TV and closes the server. */
    fun stop() {
        val tv = renderer
        val wasActive = _state.value.phase.isActive
        job?.cancel()
        job = scope.launch {
            if (wasActive && tv != null) {
                try {
                    tv.stop()
                    note("SOAP", "Stop OK (user)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    note("SOAP", "Stop (user): ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            closeServer()
            _state.update { CastState(CastPhase.Idle, it.title, it.rendererName) }
        }
    }

    /** Closes everything without telling the TV (app shutting down). */
    fun close() {
        job?.cancel()
        closeServer()
    }

    private fun finish(phase: CastPhase, message: String) {
        note("State", "$phase: $message")
        closeServer()
        _state.update { it.copy(phase = phase, message = message) }
    }

    private fun fail(message: String) = finish(CastPhase.Failed, message)

    private fun closeServer() {
        server?.stop()
        server = null
        currentURL = null
    }

    private fun friendly(e: Throwable): String = when (e) {
        is UpnpException -> when (e.code) {
            701 -> "The TV is busy with another video. Try again in a moment."
            714, 715, 716 -> "The TV can't play this file."
            else -> "The TV refused: ${e.description ?: "HTTP ${e.httpStatus}"}."
        }
        is InterruptedIOException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
            "Can't reach the TV. Check that it's on and on the same Wi-Fi."
        else -> "Couldn't play: ${e.message ?: e.javaClass.simpleName}"
    }
}
