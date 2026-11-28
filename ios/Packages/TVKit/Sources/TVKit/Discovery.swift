import Darwin
import Foundation
import Network
import os

public struct DiscoveredTV: Sendable, Identifiable, Hashable {
    public let name: String
    public let host: String
    public let model: String?
    /// The AirPlay `deviceid`, which is usually one of the TV's MAC addresses.
    public let deviceID: String?
    public var id: String { host }
}

/// Finds LG webOS TVs on the local network, two ways at once:
///
/// * **Subnet scan:** a TCP probe of the webOS SSAP port 3001 on every address of the phone's Wi-Fi subnet,
///   then the TV's name from its UPnP description (port 1576). Unicast only, so it needs just the Local
///   Network permission. This is what finds TVs like a webOS 4 model that announce themselves only by SSDP.
/// * **Bonjour:** webOS TVs from 2019 on advertise AirPlay (`_airplay._tcp`, declared in `NSBonjourServices`).
///
/// LG's own discovery, SSDP, is multicast and needs the multicast entitlement; webOS 4.1 doesn't answer a
/// unicast M-SEARCH either, hence the scan.
public enum TVDiscovery {
    public static let serviceType = "_airplay._tcp"

    public static func browse(timeout: Duration = .seconds(10)) -> AsyncThrowingStream<DiscoveredTV, any Error> {
        AsyncThrowingStream { continuation in
            let queue = DispatchQueue(label: "TVKit.discovery")
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: serviceType, domain: nil), using: .tcp)
            let seen = OSAllocatedUnfairLock(initialState: Set<String>())
            let hosts = OSAllocatedUnfairLock(initialState: Set<String>())
            let yieldOnce: @Sendable (DiscoveredTV) -> Void = { tv in
                if hosts.withLock({ $0.insert(tv.host).inserted }) { continuation.yield(tv) }
            }
            let scan = Task {
                do {
                    for try await tv in scanSubnet() { yieldOnce(tv) }
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            browser.stateUpdateHandler = { state in
                switch state {
                case .failed(let error), .waiting(let error):
                    if case .dns(let code) = error, code == DNSServiceErrorType(kDNSServiceErr_PolicyDenied) {
                        continuation.finish(throwing: TVError.localNetworkDenied)
                    } else if case .failed = state {
                        continuation.finish(throwing: TVError.unreachable)
                    }
                default:
                    break
                }
            }
            browser.browseResultsChangedHandler = { results, _ in
                for result in results {
                    guard case .service(let name, _, _, _) = result.endpoint else { continue }
                    guard seen.withLock({ $0.insert(name).inserted }) else { continue }
                    var txt: [String: String] = [:]
                    if case .bonjour(let record) = result.metadata { txt = record.dictionary }
                    Task {
                        guard let host = await resolveIPv4(result.endpoint, queue: queue),
                            await isReachable(host: host, port: 3001, timeout: .seconds(2)) == .reachable
                        else { return }
                        yieldOnce(DiscoveredTV(
                            name: cleanName(name), host: host, model: txt["model"], deviceID: txt["deviceid"]))
                    }
                }
            }
            browser.start(queue: queue)
            let timer = Task {
                try? await Task.sleep(for: timeout)
                continuation.finish()
            }
            continuation.onTermination = { _ in
                timer.cancel()
                scan.cancel()
                browser.cancel()
            }
        }
    }

    // MARK: Subnet scan

    /// Probes every address on the local IPv4 subnet(s) for port 3001, `concurrency` at a time, and yields
    /// each host that accepts, named from its UPnP description when it has one. Throws
    /// `TVError.localNetworkDenied` if iOS refuses the probes.
    public static func scanSubnet(
        port: UInt16 = 3001, timeout: Duration = .seconds(1), concurrency: Int = 48
    ) -> AsyncThrowingStream<DiscoveredTV, any Error> {
        AsyncThrowingStream { continuation in
            let candidates = localSubnetHosts()
            let task = Task {
                await withTaskGroup(of: (String, Reachability).self) { group in
                    var next = 0
                    while next < min(concurrency, candidates.count) {
                        let host = candidates[next]
                        group.addTask { (host, await isReachable(host: host, port: port, timeout: timeout)) }
                        next += 1
                    }
                    for await (host, result) in group {
                        if Task.isCancelled { break }
                        switch result {
                        case .reachable:
                            let description = await deviceDescription(host: host)
                            continuation.yield(DiscoveredTV(
                                name: description?.name ?? "LG webOS TV", host: host,
                                model: description?.model, deviceID: nil))
                        case .localNetworkDenied:
                            continuation.finish(throwing: TVError.localNetworkDenied)
                            group.cancelAll()
                            return
                        case .unreachable:
                            break
                        }
                        if next < candidates.count {
                            let host = candidates[next]
                            group.addTask { (host, await isReachable(host: host, port: port, timeout: timeout)) }
                            next += 1
                        }
                    }
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Hosts to scan: every address on each active `en*` IPv4 subnet, without the phone's own address.
    /// Subnets bigger than /22 (1022 hosts) are skipped rather than flooded.
    static func localSubnetHosts() -> [String] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(list) }
        var hosts: [String] = []
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let entry = pointer.pointee
            guard let addr = entry.ifa_addr, let maskAddr = entry.ifa_netmask,
                addr.pointee.sa_family == sa_family_t(AF_INET), String(cString: entry.ifa_name).hasPrefix("en"),
                entry.ifa_flags & UInt32(IFF_UP) != 0
            else { continue }
            let own = addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            let mask = maskAddr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            hosts += subnetHosts(ip: WakeOnLAN.dotted(own), netmask: WakeOnLAN.dotted(mask))
        }
        return Array(NSOrderedSet(array: hosts)) as? [String] ?? hosts
    }

    /// Every host address in `ip`'s subnet except `ip` itself (empty for subnets bigger than /22 or
    /// link-local addresses).
    public static func subnetHosts(ip: String, netmask: String) -> [String] {
        guard let address = WakeOnLAN.ipv4(ip), let mask = WakeOnLAN.ipv4(netmask), mask != 0 else { return [] }
        guard address >> 16 != 0xA9FE else { return [] }  // 169.254/16: no DHCP, nothing to find
        let network = address & mask
        let broadcast = network | ~mask
        guard broadcast > network + 1, broadcast - network <= 1023 else { return [] }
        return (network + 1..<broadcast).filter { $0 != address }.map(WakeOnLAN.dotted)
    }

    /// The TV's UPnP description (webOS serves it on port 1576): friendly name and model number.
    static func deviceDescription(host: String) async -> (name: String, model: String?)? {
        guard let url = URL(string: "http://\(host):1576/") else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 1.5)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        guard let (data, _) = try? await URLSession.shared.data(for: request) else { return nil }
        return parseDescription(String(decoding: data, as: UTF8.self))
    }

    /// `friendlyName` and `modelNumber` from a UPnP device description.
    public static func parseDescription(_ xml: String) -> (name: String, model: String?)? {
        func tag(_ name: String) -> String? {
            guard let open = xml.range(of: "<\(name)>"), let close = xml.range(of: "</\(name)>", range: open.upperBound..<xml.endIndex)
            else { return nil }
            let value = xml[open.upperBound..<close.lowerBound].trimmingCharacters(in: .whitespacesAndNewlines)
            return value.isEmpty ? nil : value
        }
        guard let name = tag("friendlyName") else { return nil }
        return (name, tag("modelNumber") ?? tag("modelName"))
    }

    static func cleanName(_ name: String) -> String {
        name.replacingOccurrences(of: "[LG] ", with: "")
    }

    static func resolveIPv4(_ endpoint: NWEndpoint, queue: DispatchQueue) async -> String? {
        let parameters = NWParameters.tcp
        (parameters.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options)?.version = .v4
        let connection = NWConnection(to: endpoint, using: parameters)
        return await withCheckedContinuation { (continuation: CheckedContinuation<String?, Never>) in
            let once = OSAllocatedUnfairLock(initialState: false)
            let finish: @Sendable (String?) -> Void = { value in
                guard once.withLock({ done in defer { done = true }; return !done }) else { return }
                connection.cancel()
                continuation.resume(returning: value)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if case .hostPort(let host, _) = connection.currentPath?.remoteEndpoint, case .ipv4(let address) = host {
                        finish("\(address)".split(separator: "%").first.map(String.init))
                    } else {
                        finish(nil)
                    }
                case .failed, .waiting, .cancelled:
                    finish(nil)
                default:
                    break
                }
            }
            connection.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 3) { finish(nil) }
        }
    }

    public enum Reachability: Sendable, Equatable {
        case reachable
        case unreachable
        /// iOS refused: Local Network access is off for this app.
        case localNetworkDenied
    }

    /// Opens (and closes) a TCP connection. Also how the app learns that Local Network access was denied:
    /// iOS has no API to read that permission, but a refused path reports `.localNetworkDenied`.
    public static func isReachable(host: String, port: UInt16, timeout: Duration) async -> Reachability {
        guard let nwPort = NWEndpoint.Port(rawValue: port) else { return .unreachable }
        let connection = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: .tcp)
        let queue = DispatchQueue(label: "TVKit.probe")
        return await withCheckedContinuation { (continuation: CheckedContinuation<Reachability, Never>) in
            let once = OSAllocatedUnfairLock(initialState: false)
            let finish: @Sendable (Reachability) -> Void = { value in
                guard once.withLock({ done in defer { done = true }; return !done }) else { return }
                connection.cancel()
                continuation.resume(returning: value)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    finish(.reachable)
                case .waiting(let error), .failed(let error):
                    if connection.currentPath?.unsatisfiedReason == .localNetworkDenied {
                        finish(.localNetworkDenied)
                    } else if case .dns(let code) = error, code == DNSServiceErrorType(kDNSServiceErr_PolicyDenied) {
                        finish(.localNetworkDenied)
                    } else {
                        finish(.unreachable)
                    }
                case .cancelled:
                    finish(.unreachable)
                default:
                    break
                }
            }
            connection.start(queue: queue)
            let seconds = Double(timeout.components.seconds) + Double(timeout.components.attoseconds) / 1e18
            queue.asyncAfter(deadline: .now() + seconds) { finish(.unreachable) }
        }
    }
}
