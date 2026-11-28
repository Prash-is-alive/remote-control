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

/// Finds LG webOS TVs on the local network.
///
/// SSDP (what LG's own apps use) needs multicast, i.e. the multicast entitlement. Bonjour doesn't: the
/// system's mDNS responder does the multicasting. webOS TVs from 2019 on advertise AirPlay, so this browses
/// `_airplay._tcp` (declared in `NSBonjourServices`), resolves each result to an IPv4 address, and keeps only
/// hosts that accept a connection on the webOS SSAP port 3001.
public enum TVDiscovery {
    public static let serviceType = "_airplay._tcp"

    public static func browse(timeout: Duration = .seconds(8)) -> AsyncThrowingStream<DiscoveredTV, any Error> {
        AsyncThrowingStream { continuation in
            let queue = DispatchQueue(label: "TVKit.discovery")
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: serviceType, domain: nil), using: .tcp)
            let seen = OSAllocatedUnfairLock(initialState: Set<String>())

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
                        continuation.yield(DiscoveredTV(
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
                browser.cancel()
            }
        }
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
