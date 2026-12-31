import Foundation
import AMSProtocol

struct PersistedAgentState: Codable, Sendable {
    var isDndOn: Bool
    var stateVersion: Int64
    var outgoingCounter: Int64
    /// Highest accepted counter among incoming "state" frames.
    var lastAcceptedCounter: Int64
    /// Highest accepted counter among incoming "ack" frames; nil in files written by older builds.
    var lastAcceptedAckCounter: Int64?
    var isPaused: Bool
    var isMenuBarEnabled: Bool
    var listenPort: UInt16
    var peerHost: String?
    var peerPort: UInt16
    /// DND value the Mac should have but whose shortcut failed; nil when nothing is outstanding.
    var failedApplyIsDndOn: Bool?
    var lastSyncIso: String?
    var lastSyncResult: String?

    static func initial() -> PersistedAgentState {
        PersistedAgentState(
            isDndOn: false,
            stateVersion: 0,
            outgoingCounter: 0,
            lastAcceptedCounter: 0,
            lastAcceptedAckCounter: 0,
            isPaused: false,
            isMenuBarEnabled: false,
            listenPort: ProtocolConstants.defaultMacPort,
            peerHost: nil,
            peerPort: ProtocolConstants.defaultPhonePort,
            lastSyncIso: nil,
            lastSyncResult: nil
        )
    }

    var effectiveLastAcceptedAckCounter: Int64 {
        lastAcceptedAckCounter ?? lastAcceptedCounter
    }

    var syncState: SyncState {
        SyncState(isDndOn: isDndOn, stateVersion: stateVersion)
    }
}

final class AgentStateStore: @unchecked Sendable {
    private let lock = NSLock()
    private var state: PersistedAgentState

    init() {
        if let data = try? Data(contentsOf: AgentPaths.stateFileUrl),
           let decoded = try? JSONDecoder().decode(PersistedAgentState.self, from: data) {
            self.state = decoded
        } else {
            self.state = PersistedAgentState.initial()
        }
    }

    func snapshot() -> PersistedAgentState {
        lock.lock()
        defer { lock.unlock() }
        return state
    }

    @discardableResult
    func update<T>(_ mutate: (inout PersistedAgentState) -> T) throws -> T {
        lock.lock()
        defer { lock.unlock() }
        var draft = state
        let result = mutate(&draft)
        try writeAtomically(draft)
        state = draft
        return result
    }

    private func writeAtomically(_ newState: PersistedAgentState) throws {
        try AgentPaths.ensurePrivateDirectories()
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let data = try encoder.encode(newState)
        let temporaryUrl = AgentPaths.stateFileUrl.appendingPathExtension("tmp")
        try data.write(to: temporaryUrl, options: [.atomic])
        try FileManager.default.setAttributes(
            [.posixPermissions: NSNumber(value: 0o600)],
            ofItemAtPath: temporaryUrl.path
        )
        if FileManager.default.fileExists(atPath: AgentPaths.stateFileUrl.path) {
            _ = try FileManager.default.replaceItemAt(AgentPaths.stateFileUrl, withItemAt: temporaryUrl)
        } else {
            try FileManager.default.moveItem(at: temporaryUrl, to: AgentPaths.stateFileUrl)
        }
    }
}
