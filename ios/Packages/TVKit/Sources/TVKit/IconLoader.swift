import Foundation
import os

/// Downloads app and input icons from the TV.
///
/// The TV serves them from its own web server, over HTTPS with a self-signed certificate or over plain HTTP.
/// * HTTPS: the session delegate accepts the certificate **only** for the TV's host (and only the pinned
///   certificate once paired). Every other host gets default system trust evaluation.
/// * HTTP: allowed by `NSAllowsLocalNetworking` in the app's Info.plist (local addresses only).
/// Icons are cached in memory; a failed download is retried once after 0.3 s (the TV sometimes drops a
/// request when many icons load at once).
public actor IconLoader {
    private let session: URLSession
    private var cache: [URL: Data] = [:]
    private var inFlight: [URL: Task<Data, any Error>] = [:]

    public init(trust: TVTrust) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 5
        configuration.requestCachePolicy = .returnCacheDataElseLoad
        session = URLSession(configuration: configuration, delegate: TVHostTrustDelegate(trust: trust), delegateQueue: nil)
    }

    deinit {
        session.invalidateAndCancel()
    }

    public func data(for url: URL) async throws -> Data {
        if let cached = cache[url] { return cached }
        if let running = inFlight[url] { return try await running.value }
        let session = self.session
        let task = Task<Data, any Error> {
            for attempt in 0..<2 {
                do {
                    let (data, response) = try await session.data(from: url)
                    guard (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true, !data.isEmpty else {
                        throw URLError(.badServerResponse)
                    }
                    return data
                } catch where attempt == 0 {
                    try await Task.sleep(for: .milliseconds(300))
                }
            }
            throw TVError.tv("Could not load icon")
        }
        inFlight[url] = task
        defer { inFlight[url] = nil }
        let data = try await task.value
        cache[url] = data
        return data
    }
}

/// Accepts the TV's self-signed certificate for the TV host only.
final class TVHostTrustDelegate: NSObject, URLSessionDelegate, Sendable {
    let trust: TVTrust

    init(trust: TVTrust) {
        self.trust = trust
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge) async
        -> (URLSession.AuthChallengeDisposition, URLCredential?)
    {
        let space = challenge.protectionSpace
        guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
            space.host.caseInsensitiveCompare(trust.host) == .orderedSame, let serverTrust = space.serverTrust
        else {
            return (.performDefaultHandling, nil)
        }
        return trust.evaluate(serverTrust, requestedHost: space.host)
            ? (.useCredential, URLCredential(trust: serverTrust)) : (.cancelAuthenticationChallenge, nil)
    }
}
