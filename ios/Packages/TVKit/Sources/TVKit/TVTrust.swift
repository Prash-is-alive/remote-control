import CryptoKit
import Foundation
import os
import Security

/// Trust decision for the TV's self-signed TLS certificate, scoped to one host.
///
/// The backend accepted any certificate (`CERT_NONE`). This is narrower:
/// * it is only ever consulted for connections to the configured TV host, and refuses any other host;
/// * before pairing, any certificate from that host is accepted and its SHA-256 fingerprint is remembered
///   (`observedFingerprint`), so it can be pinned once pairing succeeds (trust on first use);
/// * after pairing, only the pinned certificate is accepted. A different one fails with
///   `TVError.certificateChanged`, which the app lets the user resolve ("Trust the TV's new certificate").
public final class TVTrust: Sendable {
    public let host: String
    public let pinnedFingerprint: String?
    private let state = OSAllocatedUnfairLock(initialState: State())

    private struct State {
        var observed: String?
        var rejectedForPinMismatch = false
    }

    public init(host: String, pinnedFingerprint: String?) {
        self.host = host
        self.pinnedFingerprint = pinnedFingerprint
    }

    /// The leaf certificate fingerprint seen on the last TLS handshake (hex SHA-256).
    public var observedFingerprint: String? { state.withLock { $0.observed } }

    /// True when the last handshake was refused because the certificate no longer matches the pin.
    public var rejectedForPinMismatch: Bool { state.withLock { $0.rejectedForPinMismatch } }

    /// Decides about a server's certificate chain. `requestedHost` is the host the connection was opened to.
    public func evaluate(_ trust: SecTrust, requestedHost: String) -> Bool {
        guard requestedHost.caseInsensitiveCompare(host) == .orderedSame else { return false }
        guard let fingerprint = Self.leafFingerprint(trust) else { return false }
        return decide(fingerprint: fingerprint)
    }

    /// The pinning decision on its own, for tests.
    public func decide(fingerprint: String) -> Bool {
        state.withLock { s in
            s.observed = fingerprint
            if let pinned = pinnedFingerprint, pinned != fingerprint {
                s.rejectedForPinMismatch = true
                return false
            }
            s.rejectedForPinMismatch = false
            return true
        }
    }

    public static func leafFingerprint(_ trust: SecTrust) -> String? {
        guard let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first else {
            return nil
        }
        return fingerprint(of: SecCertificateCopyData(leaf) as Data)
    }

    public static func fingerprint(of certificateDER: Data) -> String {
        SHA256.hash(data: certificateDER).map { String(format: "%02x", $0) }.joined()
    }
}
