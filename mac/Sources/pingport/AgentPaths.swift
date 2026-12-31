import Foundation

enum AgentPaths {
    static let launchAgentLabel = "com.shovon05.pingport"
    static let homeDirectory = FileManager.default.homeDirectoryForCurrentUser

    static var dataDirectory: URL {
        homeDirectory.appendingPathComponent(".local/share/pingport", isDirectory: true)
    }

    static var socketDirectory: URL {
        dataDirectory.appendingPathComponent("run", isDirectory: true)
    }

    static var controlSocketPath: String {
        socketDirectory.appendingPathComponent("control.sock").path
    }

    static var stateFileUrl: URL {
        dataDirectory.appendingPathComponent("state.json")
    }

    /// 0600 pairing secret stored inside the 0700 data directory (zero Keychain popups
    /// across ad-hoc signed updates; protected by macOS FileVault + user permissions).
    static var secretFileUrl: URL {
        dataDirectory.appendingPathComponent("pairing-secret")
    }

    /// Last `pingport report` made while the agent was not running; consumed at agent start.
    static var pendingReportUrl: URL {
        dataDirectory.appendingPathComponent("pending-report")
    }

    static var logFileUrl: URL {
        dataDirectory.appendingPathComponent("agent.log")
    }

    static var launchAgentPlistUrl: URL {
        homeDirectory
            .appendingPathComponent("Library/LaunchAgents", isDirectory: true)
            .appendingPathComponent("\(launchAgentLabel).plist")
    }

    static var installedBinaryUrl: URL {
        homeDirectory.appendingPathComponent(".local/bin/pingport")
    }

    static func ensurePrivateDirectories() throws {
        let fileManager = FileManager.default
        for directory in [dataDirectory, socketDirectory] {
            if !fileManager.fileExists(atPath: directory.path) {
                try fileManager.createDirectory(
                    at: directory,
                    withIntermediateDirectories: true,
                    attributes: [.posixPermissions: NSNumber(value: 0o700)]
                )
            } else {
                try fileManager.setAttributes(
                    [.posixPermissions: NSNumber(value: 0o700)],
                    ofItemAtPath: directory.path
                )
            }
        }
    }

    /// Removes any legacy agent.log left by earlier versions.
    static func removeLegacyLogFile() {
        try? FileManager.default.removeItem(at: logFileUrl)
    }

    /// Logging is intentionally disabled: PingPort keeps zero activity or notification logs.
    static func appendLog(_ line: String) {
        _ = line
    }
}
