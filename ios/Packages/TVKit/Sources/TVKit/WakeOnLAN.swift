import Darwin
import Foundation

/// Wake-on-LAN magic packets.
///
/// iOS note: on a real device, **broadcast** UDP needs the `com.apple.developer.networking.multicast`
/// entitlement (granted by Apple on request to paid developer accounts). Without it the broadcast sends
/// fail with EHOSTUNREACH/EACCES. Unicast to the TV's own IP only needs the Local Network permission, so
/// every wake also goes out by unicast. Whether a sleeping TV receives a unicast packet depends on it still
/// answering ARP in standby.
public enum WakeOnLAN {
    /// 6 × 0xFF followed by the MAC address 16 times.
    public static func packet(mac: String) throws -> Data {
        let bytes = try macBytes(mac)
        var data = Data(repeating: 0xFF, count: 6)
        for _ in 0..<16 { data.append(contentsOf: bytes) }
        return data
    }

    /// Accepts `aa:bb:cc:dd:ee:ff`, `AA-BB-CC-DD-EE-FF`, `aabb.ccdd.eeff` and `aabbccddeeff`.
    public static func macBytes(_ mac: String) throws -> [UInt8] {
        let hex = mac.trimmingCharacters(in: .whitespaces).filter { !":-. ".contains($0) }
        guard hex.count == 12, hex.allSatisfy(\.isHexDigit) else { throw TVError.invalidMACAddress(mac) }
        var bytes: [UInt8] = []
        var index = hex.startIndex
        while index < hex.endIndex {
            let next = hex.index(index, offsetBy: 2)
            bytes.append(UInt8(hex[index..<next], radix: 16)!)
            index = next
        }
        return bytes
    }

    /// `aa:bb:cc:dd:ee:ff`, or nil if invalid.
    public static func normalizedMAC(_ mac: String) -> String? {
        guard let bytes = try? macBytes(mac) else { return nil }
        return bytes.map { String(format: "%02x", $0) }.joined(separator: ":")
    }

    /// The subnet-directed broadcast address for `ip` given its netmask, e.g. 192.168.1.255.
    public static func directedBroadcast(ip: String, netmask: String) -> String? {
        guard let address = ipv4(ip), let mask = ipv4(netmask) else { return nil }
        return dotted(address | ~mask)
    }

    static func ipv4(_ text: String) -> UInt32? {
        var addr = in_addr()
        guard inet_pton(AF_INET, text, &addr) == 1 else { return nil }
        return UInt32(bigEndian: addr.s_addr)
    }

    static func dotted(_ value: UInt32) -> String {
        "\(value >> 24 & 0xFF).\(value >> 16 & 0xFF).\(value >> 8 & 0xFF).\(value & 0xFF)"
    }

    /// The netmask of the local interface on the same subnet as `ip` (from `getifaddrs`), if any.
    public static func localNetmask(sharingSubnetWith ip: String) -> String? {
        guard let target = ipv4(ip) else { return nil }
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return nil }
        defer { freeifaddrs(list) }
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let entry = pointer.pointee
            guard let addr = entry.ifa_addr, let maskAddr = entry.ifa_netmask,
                addr.pointee.sa_family == sa_family_t(AF_INET)
            else { continue }
            let local = addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            let mask = maskAddr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            if mask != 0, local & mask == target & mask, local != 0x7F00_0001 {
                return dotted(mask)
            }
        }
        return nil
    }
}

/// What happened when the magic packet went out.
public struct WakeReport: Sendable, Equatable {
    public struct Attempt: Sendable, Equatable {
        public let destination: String
        public let port: UInt16
        public let isBroadcast: Bool
        /// nil on success, otherwise the `errno` text.
        public let error: String?

        public init(destination: String, port: UInt16, isBroadcast: Bool, error: String?) {
            self.destination = destination
            self.port = port
            self.isBroadcast = isBroadcast
            self.error = error
        }
    }

    public var attempts: [Attempt]

    public init(attempts: [Attempt] = []) {
        self.attempts = attempts
    }

    public var unicastSent: Bool { attempts.contains { !$0.isBroadcast && $0.error == nil } }
    public var broadcastSent: Bool { attempts.contains { $0.isBroadcast && $0.error == nil } }
    /// Broadcast was refused by the OS (no multicast entitlement on a real device).
    public var broadcastBlocked: Bool { attempts.contains { $0.isBroadcast } && !broadcastSent }
}

public protocol WakeOnLANSending: Sendable {
    func wake(mac: String, tvIP: String) throws -> WakeReport
}

/// Sends the magic packet over BSD UDP sockets: unicast to the TV (ports 9 and 7), the subnet-directed
/// broadcast (from the real netmask, not a /24 guess), and 255.255.255.255.
public struct UDPWakeOnLANSender: WakeOnLANSending {
    public init() {}

    public func wake(mac: String, tvIP: String) throws -> WakeReport {
        let packet = try WakeOnLAN.packet(mac: mac)
        var report = WakeReport()
        var targets: [(String, UInt16, Bool)] = []
        if WakeOnLAN.ipv4(tvIP) != nil {
            targets += [(tvIP, 9, false), (tvIP, 7, false)]
            if let mask = WakeOnLAN.localNetmask(sharingSubnetWith: tvIP),
                let directed = WakeOnLAN.directedBroadcast(ip: tvIP, netmask: mask)
            {
                targets.append((directed, 9, true))
            }
        }
        targets.append(("255.255.255.255", 9, true))

        for (destination, port, broadcast) in targets {
            let error = Self.send(packet, to: destination, port: port, broadcast: broadcast)
            report.attempts.append(.init(destination: destination, port: port, isBroadcast: broadcast, error: error))
        }
        if !report.unicastSent && !report.broadcastSent {
            throw TVError.wakeFailed(report.attempts.first?.error ?? "no route")
        }
        return report
    }

    /// Returns nil on success, otherwise the error text.
    static func send(_ packet: Data, to destination: String, port: UInt16, broadcast: Bool) -> String? {
        let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { return String(cString: strerror(errno)) }
        defer { Darwin.close(fd) }
        if broadcast {
            var on: Int32 = 1
            if setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &on, socklen_t(MemoryLayout<Int32>.size)) != 0 {
                return String(cString: strerror(errno))
            }
        }
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        guard inet_pton(AF_INET, destination, &addr.sin_addr) == 1 else { return "bad address" }
        let sent = packet.withUnsafeBytes { buffer in
            withUnsafePointer(to: &addr) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    sendto(fd, buffer.baseAddress, buffer.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
        return sent == packet.count ? nil : String(cString: strerror(errno))
    }
}
