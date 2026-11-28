package org.prashisalive.smartremote.support

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.prashisalive.tvkit.DiscoveredTV
import org.prashisalive.tvkit.TVDiscovery
import java.net.Inet4Address

/**
 * mDNS discovery of webOS TVs that advertise AirPlay (`_airplay._tcp`, webOS 2019 and later), the Android
 * counterpart of the iOS Bonjour browser. Each service found is resolved to an IPv4 address and kept only if the
 * SSAP port 3001 answers.
 */
object NsdDiscovery {
    private const val SERVICE_TYPE = "_airplay._tcp."

    fun airplay(context: Context): Flow<DiscoveredTV> = callbackFlow {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val seen = HashSet<String>()

        fun found(info: NsdServiceInfo) {
            val host = hostOf(info) ?: return
            val txt = info.attributes
            launch {
                if (TVDiscovery.isReachable(host, 3001, 2_000)) {
                    trySend(
                        DiscoveredTV(
                            name = TVDiscovery.cleanName(info.serviceName),
                            host = host,
                            model = txt["model"]?.toString(Charsets.UTF_8),
                            deviceID = txt["deviceid"]?.toString(Charsets.UTF_8),
                        ),
                    )
                }
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!seen.add(serviceInfo.serviceName)) return
                @Suppress("DEPRECATION") // resolveService is the API available on every supported version
                nsd.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) = found(serviceInfo)
                    },
                )
            }
        }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            close()
        }
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    private fun hostOf(info: NsdServiceInfo): String? {
        val addresses = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }
        return addresses.firstOrNull { it is Inet4Address }?.hostAddress
    }
}
