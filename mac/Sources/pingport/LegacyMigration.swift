import Foundation

/// Non-destructive migration helper from legacy AMS (`com.mac.ams`) installations.
/// Copies state and Keychain secrets only when the PingPort destination is empty.
/// Never deletes legacy files, Keychain entries, or LaunchAgent plists.
enum LegacyMigration {
    static let legacyLaunchAgentLabel = "com.mac.ams"
    static let legacyKeychainService = "com.mac.ams"

    static var legacyStateFileUrl: URL {
        AgentPaths.homeDirectory
            .appendingPathComponent(".local/share/ams", isDirectory: true)
            .appendingPathComponent("state.json")
    }

    static var legacyLaunchAgentPlistUrl: URL {
        AgentPaths.homeDirectory
            .appendingPathComponent("Library/LaunchAgents", isDirectory: true)
            .appendingPathComponent("\(legacyLaunchAgentLabel).plist")
    }

    static func migrateStateIfNeeded() {
        let fileManager = FileManager.default
        guard !fileManager.fileExists(atPath: AgentPaths.stateFileUrl.path),
              fileManager.fileExists(atPath: legacyStateFileUrl.path) else {
            return
        }
        do {
            try AgentPaths.ensurePrivateDirectories()
            try fileManager.copyItem(at: legacyStateFileUrl, to: AgentPaths.stateFileUrl)
            try fileManager.setAttributes(
                [.posixPermissions: NSNumber(value: 0o600)],
                ofItemAtPath: AgentPaths.stateFileUrl.path
            )
            AgentPaths.appendLog("migrated legacy state.json from ~/.local/share/ams (original preserved)")
        } catch {
            AgentPaths.appendLog("legacy state migration failed: \(error.localizedDescription)")
        }
    }

    static func migrateKeychainSecretIfNeeded() {
        guard KeychainSecretStore.loadSecret() == nil,
              let legacySecret = KeychainSecretStore.loadSecret(serviceName: legacyKeychainService) else {
            return
        }
        do {
            try KeychainSecretStore.saveSecret(legacySecret)
            AgentPaths.appendLog("migrated legacy pairing secret from Keychain service com.mac.ams (original preserved)")
        } catch {
            AgentPaths.appendLog("legacy Keychain migration failed: \(error.localizedDescription)")
        }
    }

    static func warnIfLegacyLaunchAgentExists() {
        if FileManager.default.fileExists(atPath: legacyLaunchAgentPlistUrl.path) {
            let warning = """
            Note: legacy LaunchAgent \(legacyLaunchAgentLabel) exists at:
              \(legacyLaunchAgentPlistUrl.path)
            It was NOT removed automatically. To avoid a port conflict on 47820, unload it:
              launchctl unload "\(legacyLaunchAgentPlistUrl.path)"
            See docs/migration-from-ams.md for full migration steps.
            """
            fputs(warning + "\n", stderr)
        }
    }
}
