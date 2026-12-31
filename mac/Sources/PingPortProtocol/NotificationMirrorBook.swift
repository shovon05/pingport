import Foundation

/// Tracks mirrored notifications on macOS separately from UNUserNotificationCenter so
/// reconciliation rules stay testable and event-driven (adapted from vmd1/gossip, Apache-2.0):
/// - drops stale `notificationPosted` arriving after a removal timestamp
/// - prunes missed `notificationRemoved` notifications when an active snapshot omits them
/// - re-sends missed `notificationDismiss` if the phone still lists a locally dismissed ID
public final class NotificationMirrorBook: @unchecked Sendable {
    public static let maxTracked = 512
    public static let syncGrace: TimeInterval = 10
    public static let dismissRetention: TimeInterval = 600

    private let lock = NSLock()
    private var shown: [String: Date] = [:]
    private var dismissedHere: [String: Date] = [:]
    private var removedAt: [String: Int64] = [:]

    public init() {}

    public var shownIdentifiers: Set<String> {
        lock.lock()
        defer { lock.unlock() }
        return Set(shown.keys)
    }

    public var isEmpty: Bool {
        lock.lock()
        defer { lock.unlock() }
        return shown.isEmpty
    }

    public func recordShown(_ identifier: String, at date: Date = Date()) {
        lock.lock()
        defer { lock.unlock() }
        shown[identifier] = date
        if shown.count > Self.maxTracked {
            for (key, _) in shown.sorted(by: { $0.value < $1.value }).prefix(shown.count - Self.maxTracked) {
                shown.removeValue(forKey: key)
            }
        }
    }

    public func forget(_ identifier: String) {
        lock.lock()
        defer { lock.unlock() }
        shown.removeValue(forKey: identifier)
    }

    public func recordRemoval(_ identifier: String, at timestamp: Int64) {
        lock.lock()
        defer { lock.unlock() }
        removedAt[identifier] = max(removedAt[identifier] ?? Int64.min, timestamp)
        shown.removeValue(forKey: identifier)
        if removedAt.count > Self.maxTracked {
            for (key, _) in removedAt.sorted(by: { $0.value < $1.value }).prefix(removedAt.count - Self.maxTracked) {
                removedAt.removeValue(forKey: key)
            }
        }
    }

    public func isStale(_ identifier: String, postedAt: Int64?) -> Bool {
        guard let postedAt else { return false }
        lock.lock()
        defer { lock.unlock() }
        guard let removed = removedAt[identifier] else { return false }
        return postedAt <= removed
    }

    public func recordDismissedHere(_ identifier: String, at date: Date = Date()) {
        lock.lock()
        defer { lock.unlock() }
        shown.removeValue(forKey: identifier)
        dismissedHere[identifier] = date
        if dismissedHere.count > Self.maxTracked {
            for (key, _) in dismissedHere.sorted(by: { $0.value < $1.value }).prefix(dismissedHere.count - Self.maxTracked) {
                dismissedHere.removeValue(forKey: key)
            }
        }
    }

    public struct SyncOutcome: Equatable, Sendable {
        public var remove: [String]
        public var redismiss: [String]

        public init(remove: [String], redismiss: [String]) {
            self.remove = remove
            self.redismiss = redismiss
        }
    }

    public func applyActiveSnapshot(liveIdentifiers: Set<String>, now: Date = Date()) -> SyncOutcome {
        lock.lock()
        defer { lock.unlock() }
        let gone = shown.filter { identifier, postedAt in
            !liveIdentifiers.contains(identifier) && now.timeIntervalSince(postedAt) > Self.syncGrace
        }.keys
        for identifier in gone {
            shown.removeValue(forKey: identifier)
        }
        dismissedHere = dismissedHere.filter { now.timeIntervalSince($0.value) < Self.dismissRetention }
        let redismiss = liveIdentifiers.filter { dismissedHere[$0] != nil }
        return SyncOutcome(remove: Array(gone).sorted(), redismiss: Array(redismiss).sorted())
    }
}
