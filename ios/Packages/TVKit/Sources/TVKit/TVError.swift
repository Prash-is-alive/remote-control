import Foundation

/// Why a TV command failed. `message` is written for people: the app shows it as is.
public enum TVError: Error, Sendable, Equatable {
    /// The TV is off, asleep, or not on this network (backend: `TV_UNREACHABLE`).
    case unreachable
    /// iOS blocked the connection: Local Network access is off for this app.
    case localNetworkDenied
    /// The TV didn't answer this request in time. The connection itself is still usable.
    case timeout(String)
    /// The connection dropped while a request was waiting.
    case connectionLost
    /// No TV address has been set.
    case notConfigured
    /// The app has no pairing key for this TV (or the TV no longer accepts it).
    case notPaired
    case pairingDeclined
    case pairingTimedOut(seconds: Int)
    case pairingFailed(String)
    /// The TV presented a different TLS certificate from the one pinned at pairing.
    case certificateChanged
    /// Refusing to reconnect for a few seconds after turning the TV off.
    case turningOff
    /// No MAC address for Wake-on-LAN.
    case noMACAddress
    case invalidMACAddress(String)
    /// The TV answered with an error (`type: error` or `returnValue: false`).
    case tv(String)
    /// The magic packet could not be sent at all.
    case wakeFailed(String)
    case invalidInput(String)
    /// The TV's pointer/button socket failed; the text says how (shown so problems can be diagnosed).
    case pointer(String)

    public var message: String {
        switch self {
        case .unreachable: "The TV is off or not reachable"
        case .localNetworkDenied: "Local Network access is off for Smart Remote"
        case .timeout(let uri): "The TV didn't respond to \(uri)"
        case .connectionLost: "Connection to the TV was lost"
        case .notConfigured: "Set the TV's IP address in Settings"
        case .notPaired: "Not paired with the TV"
        case .pairingDeclined: "Pairing was declined on the TV"
        case .pairingTimedOut(let seconds): "Nobody pressed Allow on the TV within \(seconds) seconds"
        case .pairingFailed(let detail): "Pairing failed: \(detail)"
        case .certificateChanged: "The TV's security certificate changed"
        case .turningOff: "The TV is turning off"
        case .noMACAddress: "The TV's MAC address isn't set (needed to turn it on)"
        case .invalidMACAddress(let mac): "\"\(mac)\" isn't a valid MAC address"
        case .tv(let text): text
        case .wakeFailed(let detail): "Couldn't send the wake signal: \(detail)"
        case .invalidInput(let text): text
        case .pointer(let detail): "Remote buttons failed: \(detail)"
        }
    }

    /// Errors that mean "the TV is not there", which the UI treats as the TV being off rather than a failure.
    public var meansTVIsOff: Bool {
        switch self {
        case .unreachable, .turningOff: true
        default: false
        }
    }
}

extension TVError: LocalizedError {
    public var errorDescription: String? { message }
}

extension TVError {
    /// Maps any error to a `TVError`, like the backend's `friendly_error`: network failures become
    /// `.unreachable`, TV errors keep their text.
    public init(_ error: any Error) {
        if let tv = error as? TVError {
            self = tv
        } else if let failure = error as? SocketFailure {
            self = failure.error
        } else if error is CancellationError {
            self = .connectionLost
        } else {
            self = .unreachable
        }
    }
}

/// A WebSocket that couldn't be opened, with the low-level reason kept for diagnosis.
public struct SocketFailure: Error, Sendable, Equatable, CustomStringConvertible {
    public let error: TVError
    public let detail: String

    public init(error: TVError, detail: String) {
        self.error = error
        self.detail = detail
    }

    public var description: String { detail }
}
