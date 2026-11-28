import Foundation
import os
import Security

/// Where the pairing key and the pinned certificate fingerprint live, per TV host.
/// Replaces the backend's `data/tv_client_key.json`.
public protocol PairingStore: Sendable {
    func clientKey(for host: String) -> String?
    func setClientKey(_ key: String?, for host: String) throws
    func certificatePin(for host: String) -> String?
    func setCertificatePin(_ pin: String?, for host: String) throws
}

/// Keychain storage: generic passwords, readable after the first unlock, never synced or backed up to
/// another device (`…ThisDeviceOnly`).
public struct KeychainPairingStore: PairingStore {
    public let service: String

    public init(service: String = "org.prash-is-alive.SmartRemote") {
        self.service = service
    }

    public func clientKey(for host: String) -> String? { read(account: "client-key:" + host) }
    public func setClientKey(_ key: String?, for host: String) throws { try write(key, account: "client-key:" + host) }
    public func certificatePin(for host: String) -> String? { read(account: "cert-pin:" + host) }
    public func setCertificatePin(_ pin: String?, for host: String) throws { try write(pin, account: "cert-pin:" + host) }

    private func baseQuery(account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecUseDataProtectionKeychain as String: true,
        ]
    }

    private func read(account: String) -> String? {
        var query = baseQuery(account: account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    private func write(_ value: String?, account: String) throws {
        let query = baseQuery(account: account)
        guard let value else {
            let status = SecItemDelete(query as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status: status) }
            return
        }
        let data = Data(value.utf8)
        let update: [String: Any] = [kSecValueData as String: data]
        var status = SecItemUpdate(query as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(add as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }
}

public struct KeychainError: Error, Equatable, CustomStringConvertible {
    public let status: OSStatus
    public var description: String {
        (SecCopyErrorMessageString(status, nil) as String?) ?? "Keychain error \(status)"
    }
}

/// In-memory storage for tests and the demo TV.
public final class InMemoryPairingStore: PairingStore {
    private let values = OSAllocatedUnfairLock(initialState: [String: String]())

    public init(clientKeys: [String: String] = [:]) {
        values.withLock { dict in
            for (host, key) in clientKeys { dict["key:" + host] = key }
        }
    }

    public func clientKey(for host: String) -> String? { values.withLock { $0["key:" + host] } }
    public func setClientKey(_ key: String?, for host: String) throws { values.withLock { $0["key:" + host] = key } }
    public func certificatePin(for host: String) -> String? { values.withLock { $0["pin:" + host] } }
    public func setCertificatePin(_ pin: String?, for host: String) throws { values.withLock { $0["pin:" + host] = pin } }
}
