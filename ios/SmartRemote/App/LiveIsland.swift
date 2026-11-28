import ActivityKit
import os

/// App side of the island's buttons: `IslandButtonIntent` (shared with the widget extension) calls this in
/// the app's process.
enum IslandActionHandler {
    static func perform(_ action: IslandAction) async {
        await RemoteModel.shared.performIslandAction(action)
    }
}

/// The remote's Live Activity. It starts while the app is open (the only time iOS allows it), and iOS
/// shows it in the Dynamic Island and on the Lock Screen once the app goes to the background; tapping it
/// opens the app.
final class LiveIsland {
    typealias State = RemoteActivityAttributes.ContentState

    private var activity: Activity<RemoteActivityAttributes>?
    private(set) var state: State?
    /// Updates go out one after another, so a late one never overwrites a newer one.
    private var chain: Task<Void, Never>?
    private let log = Logger(subsystem: "SmartRemote", category: "island")

    /// The running activity, or one left from an earlier launch (other leftovers are ended).
    private func adopt() -> Activity<RemoteActivityAttributes>? {
        if let activity, Self.isRunning(activity) { return activity }
        let running = Activity<RemoteActivityAttributes>.activities.filter(Self.isRunning)
        for extra in running.dropFirst() {
            let id = extra.id
            Task { await Self.end(id: id) }
        }
        activity = running.first
        state = activity?.content.state
        return activity
    }

    private static func isRunning(_ activity: Activity<RemoteActivityAttributes>) -> Bool {
        activity.activityState == .active || activity.activityState == .stale
    }

    /// Starts the activity if there's none (call while the app is in the foreground), else updates it.
    func show(_ new: State, tvName: String) {
        if adopt() != nil {
            update(new)
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do {
            activity = try Activity.request(
                attributes: RemoteActivityAttributes(tvName: tvName),
                content: ActivityContent(state: new, staleDate: nil)
            )
            state = new
        } catch {
            log.error("Couldn't start the Live Activity: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Queues an update if the state changed.
    func update(_ new: State) {
        guard let id = adopt()?.id, new != state else { return }
        state = new
        let previous = chain
        chain = Task {
            await previous?.value
            await Self.push(new, to: id)
        }
    }

    /// Updates and waits until it's on screen (button presses, before the app may be suspended again).
    func set(_ new: State) async {
        update(new)
        await chain?.value
    }

    func end() {
        let ids = Activity<RemoteActivityAttributes>.activities.map(\.id)
        activity = nil
        state = nil
        guard !ids.isEmpty else { return }
        Task {
            for id in ids { await Self.end(id: id) }
        }
    }

    // ActivityKit's `Activity` isn't Sendable and its async methods run off the main actor, so these look
    // the activity up by its ID where they run instead of handing one across.

    @concurrent nonisolated private static func push(_ state: State, to id: String) async {
        guard let activity = Activity<RemoteActivityAttributes>.activities.first(where: { $0.id == id }) else { return }
        await activity.update(ActivityContent(state: state, staleDate: nil))
    }

    @concurrent nonisolated private static func end(id: String) async {
        guard let activity = Activity<RemoteActivityAttributes>.activities.first(where: { $0.id == id }) else { return }
        await activity.end(nil, dismissalPolicy: .immediate)
    }
}
