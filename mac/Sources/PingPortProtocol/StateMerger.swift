import Foundation

public struct SyncState: Equatable, Codable, Sendable {
    public let isDndOn: Bool
    public let stateVersion: Int64

    public init(isDndOn: Bool, stateVersion: Int64) {
        self.isDndOn = isDndOn
        self.stateVersion = max(0, stateVersion)
    }
}

public struct MergeResult: Equatable, Sendable {
    public let state: SyncState
    public let didChangeLocalState: Bool

    public init(state: SyncState, didChangeLocalState: Bool) {
        self.state = state
        self.didChangeLocalState = didChangeLocalState
    }
}

public enum StateMerger {
    /// Higher stateVersion wins. On a tie, DND on wins. Never uses wall clock.
    public static func merge(current: SyncState, incoming: SyncState) -> MergeResult {
        if incoming.stateVersion > current.stateVersion {
            return MergeResult(
                state: incoming,
                didChangeLocalState: incoming.isDndOn != current.isDndOn
            )
        }
        if incoming.stateVersion < current.stateVersion {
            return MergeResult(state: current, didChangeLocalState: false)
        }
        // Tie on stateVersion: DND on wins.
        let resolvedIsDndOn = current.isDndOn || incoming.isDndOn
        let resolved = SyncState(isDndOn: resolvedIsDndOn, stateVersion: current.stateVersion)
        return MergeResult(
            state: resolved,
            didChangeLocalState: resolvedIsDndOn != current.isDndOn
        )
    }

    public static func nextUserState(isDndOn: Bool, highestSeenVersion: Int64) -> SyncState {
        SyncState(isDndOn: isDndOn, stateVersion: max(0, highestSeenVersion) + 1)
    }

    /// New state for an observed local DND value, or nil when it matches what is already stored
    /// (late echoes and duplicate reports must not bump the version).
    public static func localChange(current: SyncState, observedIsDndOn: Bool) -> SyncState? {
        guard observedIsDndOn != current.isDndOn else { return nil }
        return nextUserState(isDndOn: observedIsDndOn, highestSeenVersion: current.stateVersion)
    }

    /// State carried by an ack. A paused receiver echoes the sender's state so it never drives the peer.
    public static func ackState(isPaused: Bool, current: SyncState, incoming: SyncState) -> SyncState {
        isPaused ? incoming : current
    }
}

/// Suppresses echoed Shortcuts automation reports while a Shortcut is running or during
/// the post-exit settle window (adapted from vmd1/gossip, Apache-2.0).
/// A report differing from the state being applied immediately overrides as a real user action.
public final class EchoFilter: @unchecked Sendable {
    private let lock = NSLock()
    private let settleSeconds: TimeInterval
    private var shortcutsInFlight: Int = 0
    private var lastAppliedTarget: Bool?
    private var lastFinishedUptime: TimeInterval?

    public init(settleSeconds: TimeInterval = ProtocolConstants.macEchoSettleSeconds) {
        self.settleSeconds = settleSeconds
    }

    public func beginApplying(targetIsDndOn: Bool) {
        lock.lock()
        shortcutsInFlight += 1
        lastAppliedTarget = targetIsDndOn
        lock.unlock()
    }

    public func endApplying(nowUptime: TimeInterval = ProcessInfo.processInfo.systemUptime) {
        lock.lock()
        shortcutsInFlight = max(0, shortcutsInFlight - 1)
        lastFinishedUptime = nowUptime
        lock.unlock()
    }

    /// Returns true if the report should be ignored as an echo of our own Shortcut run.
    public func shouldIgnoreReport(
        reportedIsDndOn: Bool,
        nowUptime: TimeInterval = ProcessInfo.processInfo.systemUptime
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard let target = lastAppliedTarget else {
            return false
        }
        let withinSettleWindow: Bool
        if shortcutsInFlight > 0 {
            withinSettleWindow = true
        } else if let finished = lastFinishedUptime {
            withinSettleWindow = (nowUptime - finished) < settleSeconds
        } else {
            withinSettleWindow = false
        }
        guard withinSettleWindow else {
            lastAppliedTarget = nil
            lastFinishedUptime = nil
            return false
        }
        if reportedIsDndOn == target {
            return true
        }
        // User changed DND to the opposite state; cancel echo suppression.
        lastAppliedTarget = nil
        lastFinishedUptime = nil
        return false
    }
}
