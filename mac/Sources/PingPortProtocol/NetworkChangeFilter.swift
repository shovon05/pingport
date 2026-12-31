import Foundation

/// Reduces noisy network path updates to the ones that matter for reaching the peer.
public struct NetworkChangeFilter: Sendable {
    private var hasSeenFirstUpdate = false
    private var lastOnlineSignature: String?

    public init() {}

    /// `signature` is nil while offline. Returns a sync reason, or nil if nothing relevant changed.
    /// The first update only sets the baseline, because agent start already syncs.
    public mutating func syncReason(signature: String?) -> String? {
        let previous = lastOnlineSignature
        let isFirst = !hasSeenFirstUpdate
        hasSeenFirstUpdate = true
        lastOnlineSignature = signature
        guard let signature, !isFirst else { return nil }
        guard let previous else { return "network-restored" }
        return previous == signature ? nil : "network-change"
    }
}
