import Foundation
import TVKit

/// Sends pointer-socket messages strictly in order, one at a time (an actor would not guarantee order).
///
/// Touch moves arrive at up to 120 Hz. Consecutive moves (and scrolls) waiting in the queue merge into one,
/// so a slow network gets fewer, larger moves instead of falling behind the finger. Moves are paced to at
/// most 60 a second, the rate the web app sent.
final class PointerQueue {
    private var queue: [PointerMessage] = []
    private var draining = false
    private var lastMove = ContinuousClock.now
    private let send: (PointerMessage) async throws -> Void
    var onError: (TVError) -> Void = { _ in }

    init(send: @escaping (PointerMessage) async throws -> Void) {
        self.send = send
    }

    func enqueue(_ message: PointerMessage, mergeable: Bool = true) {
        if mergeable, let last = queue.last, let merged = last.merged(with: message) {
            queue[queue.count - 1] = merged
        } else {
            queue.append(message)
        }
        guard !draining else { return }
        draining = true
        Task { await drain() }
    }

    private func drain() async {
        while !queue.isEmpty {
            let message = queue.removeFirst()
            if case .move = message {
                let wait = .milliseconds(16) - (ContinuousClock.now - lastMove)
                if wait > .zero { try? await Task.sleep(for: wait) }
                lastMove = .now
            }
            do {
                try await send(message)
            } catch {
                onError(TVError(error))
                queue.removeAll()  // don't replay a backlog of stale moves later
            }
        }
        draining = false
    }
}
