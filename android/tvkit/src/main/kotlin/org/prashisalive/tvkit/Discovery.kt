package org.prashisalive.tvkit

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

data class DiscoveredTV(
    val name: String,
    val host: String,
    val model: String? = null,
    /** The AirPlay `deviceid` (usually one of the TV's MACs), when found over mDNS. */
    val deviceID: String? = null,
)

/**
 * Finds LG webOS TVs on the local network (port of `Discovery.swift`):
 *
 * * **SSDP:** LG's own discovery. Multicast is allowed on Android (it needs the entitlement on iOS).
 * * **Subnet scan:** a TCP probe of the SSAP port 3001 on every address of the phone's subnet, named from the
 *   TV's UPnP description on port 1576. Finds TVs that don't answer SSDP.
 * * mDNS (`_airplay._tcp`) lives in the app, since `NsdManager` is an Android API.
 */
object TVDiscovery {
    const val SSDP_SEARCH_TARGET = "urn:lge-com:service:webos-second-screen:1"

    private val http: OkHttpClient by lazy {
        OkHttpConnectorDefaults.base.newBuilder().callTimeout(1500, TimeUnit.MILLISECONDS).build()
    }

    /** SSDP and the subnet scan together, each TV once. */
    fun discover(timeoutMillis: Long = 8_000): Flow<DiscoveredTV> = channelFlow {
        val seen = HashSet<String>()
        val lock = Any()
        fun firstTime(tv: DiscoveredTV) = synchronized(lock) { seen.add(tv.host) }
        launch { ssdp(timeoutMillis).collect { if (firstTime(it)) send(it) } }
        launch { scanSubnet().collect { if (firstTime(it)) send(it) } }
    }

    // SSDP

    fun ssdp(timeoutMillis: Long = 4_000): Flow<DiscoveredTV> = channelFlow {
        val message = (
            "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                "ST: $SSDP_SEARCH_TARGET\r\n\r\n"
            ).toByteArray()
        val socket = DatagramSocket()
        try {
            socket.soTimeout = 500
            val group = InetAddress.getByName("239.255.255.250")
            runInterruptible(Dispatchers.IO) {
                repeat(2) { socket.send(DatagramPacket(message, message.size, group, 1900)) }
            }
            val hosts = HashSet<String>()
            val buffer = ByteArray(2048)
            withTimeoutOrNull(timeoutMillis) {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    val received = runInterruptible(Dispatchers.IO) {
                        try {
                            socket.receive(packet)
                            true
                        } catch (_: SocketTimeoutException) {
                            false
                        }
                    }
                    if (!received) continue
                    val reply = String(packet.data, 0, packet.length)
                    val host = parseSSDPLocation(reply)?.let { runCatching { URI(it).host }.getOrNull() }
                        ?: packet.address.hostAddress ?: continue
                    if (!hosts.add(host)) continue
                    launch {
                        val description = deviceDescription(host)
                        send(DiscoveredTV(cleanName(description?.first ?: "LG webOS TV"), host, description?.second))
                    }
                }
            }
        } catch (_: Exception) {
            // No multicast route (e.g. emulator): the subnet scan still runs.
        } finally {
            socket.close()
        }
    }.flowOn(Dispatchers.IO)

    fun parseSSDPLocation(reply: String): String? =
        reply.lineSequence().firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.ifEmpty { null }

    // Subnet scan

    /** Probes every address on the local IPv4 subnet(s) for [port], [concurrency] at a time. */
    fun scanSubnet(port: Int = 3001, timeoutMillis: Int = 1_000, concurrency: Int = 48): Flow<DiscoveredTV> =
        channelFlow {
            val candidates = localSubnetHosts()
            val permits = Semaphore(concurrency)
            coroutineScope {
                for (host in candidates) {
                    launch {
                        val reachable = permits.withPermit { isReachable(host, port, timeoutMillis) }
                        if (reachable) {
                            val description = deviceDescription(host)
                            send(DiscoveredTV(cleanName(description?.first ?: "LG webOS TV"), host, description?.second))
                        }
                    }
                }
            }
        }.flowOn(Dispatchers.IO)

    /** Hosts to scan: every address on each local IPv4 subnet (Wi-Fi/Ethernet, not mobile data), without our own. */
    fun localSubnetHosts(): List<String> = WakeOnLAN.localIPv4Interfaces()
        .filter { (name, _, _) -> !name.startsWith("rmnet") && !name.startsWith("ccmni") && !name.startsWith("dummy") && !name.startsWith("tun") }
        .flatMap { (_, own, prefix) -> subnetHosts(WakeOnLAN.dotted(own), WakeOnLAN.dotted(WakeOnLAN.prefixToMask(prefix))) }
        .distinct()

    /** Every host in [ip]'s subnet except [ip] itself (empty for subnets bigger than /22 or link-local). */
    fun subnetHosts(ip: String, netmask: String): List<String> {
        val address = WakeOnLAN.ipv4(ip) ?: return emptyList()
        val mask = WakeOnLAN.ipv4(netmask) ?: return emptyList()
        if (mask == 0) return emptyList()
        if (address ushr 16 == 0xA9FE) return emptyList() // 169.254/16: no DHCP, nothing to find
        val network = address and mask
        val broadcast = network or mask.inv()
        val count = (broadcast.toLong() and 0xFFFFFFFFL) - (network.toLong() and 0xFFFFFFFFL)
        if (count < 2 || count > 1023) return emptyList()
        return (1 until count).map { network + it.toInt() }.filter { it != address }.map(WakeOnLAN::dotted)
    }

    /** The TV's UPnP description (webOS serves it on port 1576): friendly name and model number. */
    suspend fun deviceDescription(host: String): Pair<String, String?>? = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url("http://$host:1576/").build()).execute().use { response ->
                if (!response.isSuccessful) null else parseDescription(response.body.string())
            }
        } catch (_: Exception) {
            null
        }
    }

    /** `friendlyName` and `modelNumber` from a UPnP device description. */
    fun parseDescription(xml: String): Pair<String, String?>? {
        fun tag(name: String): String? {
            val open = xml.indexOf("<$name>").takeIf { it >= 0 } ?: return null
            val start = open + name.length + 2
            val close = xml.indexOf("</$name>", start).takeIf { it >= 0 } ?: return null
            return xml.substring(start, close).trim().ifEmpty { null }
        }
        val name = tag("friendlyName") ?: return null
        return name to (tag("modelNumber") ?: tag("modelName"))
    }

    fun cleanName(name: String) = name.replace("[LG] ", "")

    /** Opens (and closes) a TCP connection. */
    suspend fun isReachable(host: String, port: Int, timeoutMillis: Int): Boolean = runInterruptible(Dispatchers.IO) {
        try {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMillis) }
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** The shared OkHttp client, reachable without the connector class. */
internal object OkHttpConnectorDefaults {
    val base: OkHttpClient get() = OkHttpWebSocketConnector.sharedClient
}
