package org.prashisalive.tvkit

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Wake-on-LAN magic packets (port of `WakeOnLAN.swift`). Unlike iOS, Android lets any app send UDP broadcasts,
 * so the packet goes out by broadcast and by unicast to the TV's last known IP.
 */
object WakeOnLAN {
    /** 6 × 0xFF followed by the MAC address 16 times. */
    fun packet(mac: String): ByteArray {
        val bytes = macBytes(mac)
        return ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { bytes[it % 6] }
    }

    /** Accepts `aa:bb:cc:dd:ee:ff`, `AA-BB-CC-DD-EE-FF`, `aabb.ccdd.eeff` and `aabbccddeeff`. */
    fun macBytes(mac: String): ByteArray {
        val hex = mac.trim().filterNot { it in ":-. " }
        if (hex.length != 12 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            throw TVError.InvalidMACAddress(mac)
        }
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** `aa:bb:cc:dd:ee:ff`, or null if invalid. */
    fun normalizedMAC(mac: String): String? = try {
        macBytes(mac).joinToString(":") { "%02x".format(it) }
    } catch (_: TVError) {
        null
    }

    /** The subnet-directed broadcast address for [ip] given its netmask, e.g. 192.168.1.255. */
    fun directedBroadcast(ip: String, netmask: String): String? {
        val address = ipv4(ip) ?: return null
        val mask = ipv4(netmask) ?: return null
        return dotted(address or mask.inv())
    }

    /** Strict dotted-quad parsing (no DNS lookups). */
    fun ipv4(text: String): Int? {
        val parts = text.trim().split('.')
        if (parts.size != 4) return null
        var value = 0
        for (part in parts) {
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            val n = part.toInt()
            if (n > 255) return null
            value = (value shl 8) or n
        }
        return value
    }

    fun dotted(value: Int): String =
        "${value ushr 24 and 0xFF}.${value ushr 16 and 0xFF}.${value ushr 8 and 0xFF}.${value and 0xFF}"

    fun prefixToMask(prefix: Int): Int = if (prefix <= 0) 0 else (-1 shl (32 - prefix.coerceAtMost(32)))

    /** Every local IPv4 address with its prefix length, on interfaces that are up and not loopback. */
    fun localIPv4Interfaces(): List<Triple<String, Int, Int>> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { nif ->
                nif.interfaceAddresses.mapNotNull { a ->
                    val addr = a.address as? Inet4Address ?: return@mapNotNull null
                    Triple(nif.name, ipv4(addr.hostAddress) ?: return@mapNotNull null, a.networkPrefixLength.toInt())
                }
            }
    } catch (_: Exception) {
        emptyList()
    }

    /** The netmask of the local interface on the same subnet as [ip], if any. */
    fun localNetmask(sharingSubnetWith: String): String? {
        val target = ipv4(sharingSubnetWith) ?: return null
        for ((_, local, prefix) in localIPv4Interfaces()) {
            val mask = prefixToMask(prefix)
            if (mask != 0 && local and mask == target and mask) return dotted(mask)
        }
        return null
    }
}

/** What happened when the magic packet went out. */
data class WakeReport(val attempts: List<Attempt> = emptyList()) {
    data class Attempt(val destination: String, val port: Int, val isBroadcast: Boolean, val error: String?)

    val unicastSent: Boolean get() = attempts.any { !it.isBroadcast && it.error == null }
    val broadcastSent: Boolean get() = attempts.any { it.isBroadcast && it.error == null }

    operator fun plus(other: WakeReport) = WakeReport(attempts + other.attempts)
}

fun interface WakeOnLANSending {
    fun wake(mac: String, tvIP: String): WakeReport
}

/** Unicast to the TV (ports 9 and 7), the subnet-directed broadcast (real netmask), and 255.255.255.255. */
class UDPWakeOnLANSender : WakeOnLANSending {
    override fun wake(mac: String, tvIP: String): WakeReport {
        val packet = WakeOnLAN.packet(mac)
        val targets = mutableListOf<Triple<String, Int, Boolean>>()
        if (WakeOnLAN.ipv4(tvIP) != null) {
            targets += Triple(tvIP, 9, false)
            targets += Triple(tvIP, 7, false)
            val mask = WakeOnLAN.localNetmask(tvIP)
            val directed = mask?.let { WakeOnLAN.directedBroadcast(tvIP, it) }
            if (directed != null) targets += Triple(directed, 9, true)
        }
        targets += Triple("255.255.255.255", 9, true)
        val report = WakeReport(targets.map { (destination, port, broadcast) ->
            WakeReport.Attempt(destination, port, broadcast, send(packet, destination, port, broadcast))
        })
        if (!report.unicastSent && !report.broadcastSent) {
            throw TVError.WakeFailed(report.attempts.firstOrNull()?.error ?: "no route")
        }
        return report
    }

    /** Null on success, otherwise the error text. */
    private fun send(packet: ByteArray, destination: String, port: Int, broadcast: Boolean): String? = try {
        DatagramSocket().use { socket ->
            socket.broadcast = broadcast
            socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(destination), port))
        }
        null
    } catch (e: Exception) {
        e.message ?: e::class.java.simpleName
    }
}
