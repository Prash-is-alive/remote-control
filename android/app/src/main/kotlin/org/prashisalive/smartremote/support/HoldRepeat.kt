package org.prashisalive.smartremote.support

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Press-and-hold repeat shared by every repeating control (port of `HoldRepeat` in `Feedback.swift`): after
 * [DELAY_MILLIS] the action fires, then repeats every [INTERVAL_MILLIS], for at most [MAX_DURATION_MILLIS].
 * Main thread only.
 */
class HoldRepeat(fire: (() -> Unit)?, private val onEnd: () -> Unit = {}, scope: CoroutineScope = mainScope) {
    var fired = false
        private set
    var ended = false
        private set
    private val job: Job?

    init {
        active += this
        job = fire?.let {
            scope.launch {
                delay(DELAY_MILLIS)
                fired = true
                it()
                var elapsed = DELAY_MILLIS
                while (true) {
                    delay(INTERVAL_MILLIS)
                    elapsed += INTERVAL_MILLIS
                    if (elapsed > MAX_DURATION_MILLIS) {
                        end()
                        return@launch
                    }
                    it()
                }
            }
        }
    }

    fun end() {
        if (ended) return
        ended = true
        job?.cancel()
        active -= this
        onEnd()
    }

    companion object {
        const val DELAY_MILLIS = 420L
        const val INTERVAL_MILLIS = 130L
        const val MAX_DURATION_MILLIS = 10_000L
        private val mainScope = MainScope()

        /** Holds running now. All of them end when the app goes to the background (it may never see the finger lift). */
        private val active = mutableSetOf<HoldRepeat>()

        fun endAll() = active.toList().forEach { it.end() }
    }
}
