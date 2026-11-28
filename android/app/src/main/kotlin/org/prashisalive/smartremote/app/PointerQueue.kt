package org.prashisalive.smartremote.app

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.prashisalive.tvkit.PointerMessage
import org.prashisalive.tvkit.TVError

/**
 * Sends pointer-socket messages strictly in order, one at a time (port of `PointerQueue.swift`). Runs on the main
 * thread. Consecutive moves (and scrolls) waiting in the queue merge into one, so a slow network gets fewer,
 * larger moves instead of falling behind the finger. Moves are paced to at most 60 a second.
 */
class PointerQueue(
    private val scope: CoroutineScope,
    private val send: suspend (PointerMessage) -> Unit,
) {
    private val queue = ArrayDeque<PointerMessage>()
    private var draining = false
    private var lastMove = 0L
    var onError: (TVError) -> Unit = {}

    fun enqueue(message: PointerMessage, mergeable: Boolean = true) {
        val merged = if (mergeable) queue.lastOrNull()?.merged(message) else null
        if (merged != null) queue[queue.lastIndex] = merged else queue.addLast(message)
        if (draining) return
        draining = true
        scope.launch { drain() }
    }

    fun clear() = queue.clear()

    private suspend fun drain() {
        while (queue.isNotEmpty()) {
            val message = queue.removeFirst()
            if (message is PointerMessage.Move) {
                val wait = 16 - (SystemClock.uptimeMillis() - lastMove)
                if (wait > 0) delay(wait)
                lastMove = SystemClock.uptimeMillis()
            }
            try {
                send(message)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                onError(TVError.from(e))
                queue.clear() // don't replay a backlog of stale moves later
            }
        }
        draining = false
    }
}
