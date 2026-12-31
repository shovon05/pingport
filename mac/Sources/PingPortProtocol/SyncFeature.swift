import Foundation

/// Per-device toggles persisted in PingPort state for the two PingPort features only
/// (adapted from vmd1/gossip, Apache-2.0): Notifications and Do Not Disturb.
public enum SyncFeature: String, CaseIterable, Identifiable, Sendable {
    case notifications
    case dnd

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .notifications: return "Notification mirroring"
        case .dnd: return "Do Not Disturb sync"
        }
    }

    public var detail: String {
        switch self {
        case .notifications:
            return "Mirror phone notifications on this Mac with icons, OTP copy, buttons, smart replies, and inline reply."
        case .dnd:
            return "Keep Focus / Do Not Disturb matched between this Mac and your phone."
        }
    }
}
