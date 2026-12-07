package org.prashisalive.smartremote.cast

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.prashisalive.tvkit.media.CastPhase
import org.prashisalive.tvkit.media.CastSession
import org.prashisalive.tvkit.media.CastState
import org.prashisalive.tvkit.media.DlnaDiagnostics

/**
 * "Play a video from this phone": the picked file, the [CastSession] that streams it to the TV, and the
 * foreground service that keeps the phone serving while the screen is off. App-scoped and main-thread only.
 */
class CastController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val tvHost: () -> String?,
    private val record: (String) -> Unit,
) {
    val session = CastSession(scope, { LocalAddresses.facing(it) })

    var state by mutableStateOf(CastState())
        private set

    /** When [state] last changed, for smoothing the position between the TV's once-a-second answers. */
    var stateAtMillis by mutableLongStateOf(SystemClock.elapsedRealtime())
        private set

    var file by mutableStateOf<LocalVideo?>(null)
        private set
    var inspecting by mutableStateOf(false)
        private set
    var pickError by mutableStateOf<String?>(null)
        private set

    init {
        scope.launch {
            session.state.collect { new ->
                val old = state
                state = new
                stateAtMillis = SystemClock.elapsedRealtime()
                if (old.phase != new.phase) {
                    record("cast: ${new.phase}${new.message?.let { " ($it)" } ?: ""}")
                    if (new.phase.isActive) CastService.start(context) else CastService.stop(context)
                }
            }
        }
    }

    fun pick(uri: Uri) {
        inspecting = true
        pickError = null
        scope.launch {
            try {
                val video = withContext(Dispatchers.IO) { LocalVideo.inspect(context, uri) }
                file = video
                record("cast: picked ${video.describe()}")
            } catch (e: Exception) {
                pickError = "Couldn't read that file: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                inspecting = false
            }
        }
    }

    /** Starts streaming the picked file; false with a reason when it can't. */
    fun play(): String? {
        val video = file ?: return "Pick a video first"
        val host = tvHost()?.takeIf { it.isNotBlank() } ?: return "Set up your TV first"
        session.play(host, ContentUriSource(context, video))
        return null
    }

    fun togglePause() = session.togglePause()
    fun seekTo(millis: Long) = session.seekTo(millis)
    fun seekBy(millis: Long) = session.seekBy(millis)
    fun stop() = session.stop()

    /** Position now, moving on between polls while playing (never more than 1.5 s ahead of the TV's answer). */
    fun livePosition(nowElapsed: Long): Long {
        val s = state
        if (s.phase != CastPhase.Playing) return s.positionMillis
        val ahead = (nowElapsed - stateAtMillis).coerceIn(0, 1_500)
        val position = s.positionMillis + ahead
        return s.durationMillis?.let { minOf(position, it) } ?: position
    }

    suspend fun diagnostics(): List<String> {
        val out = mutableListOf("", "== Local media streaming (DLNA, read-only)")
        out += "Picked file: ${file?.describe() ?: "none"}"
        file?.compatibilityWarning?.let { out += "  Warning shown: $it" }
        out += "Session now: ${state.phase}${state.message?.let { " ($it)" } ?: ""}; renderer ${state.rendererName ?: "-"}"
        val host = tvHost()
        if (host.isNullOrBlank()) {
            out += "No TV configured"
            return out
        }
        out += DlnaDiagnostics.run(host, withContext(Dispatchers.IO) { LocalAddresses.facing(host) }, session)
        return out
    }
}
