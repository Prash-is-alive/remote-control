package org.prashisalive.tvkit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request

/**
 * Downloads app and input icons from the TV (port of `IconLoader.swift`). HTTPS uses a client that trusts only
 * the TV (pinned certificate once paired); plain HTTP is allowed by the app's network security config. Icons are
 * cached in memory; a failed download is retried once after 0.3 s (the TV sometimes drops a request when many
 * icons load at once).
 */
class IconLoader(private val trust: TVTrust) {
    private val client = OkHttpWebSocketConnector.clientFor(OkHttpWebSocketConnector.sharedClient, "https://x", trust, 5_000)
        .newBuilder().readTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val cache = HashMap<String, ByteArray>()
    private val inFlight = HashMap<String, Deferred<ByteArray>>()

    suspend fun data(url: String): ByteArray {
        val task = lock.withLock {
            cache[url]?.let { return it }
            inFlight.getOrPut(url) { scope.async { download(url) } }
        }
        try {
            val bytes = task.await()
            lock.withLock { cache[url] = bytes }
            return bytes
        } finally {
            lock.withLock { if (inFlight[url] === task) inFlight.remove(url) }
        }
    }

    private suspend fun download(url: String): ByteArray {
        repeat(2) { attempt ->
            val bytes = runCatching {
                runInterruptible {
                    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        if (!response.isSuccessful) null else response.body.bytes().takeIf { it.isNotEmpty() }
                    }
                }
            }.getOrNull()
            if (bytes != null) return bytes
            if (attempt == 0) delay(300)
        }
        throw TVError.TV("Could not load icon")
    }
}
