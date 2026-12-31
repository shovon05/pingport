import Foundation

enum AgentPaths {
    static let launchAgentLabel = "com.mac.ams"
    static let homeDirectory = FileManager.default.homeDirectoryForCurrentUser

    static var dataDirectory: URL {
        homeDirectory.appendingPathComponent(".local/share/ams", isDirectory: true)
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

    /// Last `ams report` made while the agent was not running; consumed at agent start.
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
        homeDirectory.appendingPathComponent(".local/bin/ams")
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

    static func appendLog(_ line: String) {
        try? ensurePrivateDirectories()
        let timestamp = ISO8601DateFormatter().string(from: Date())
        let formatted = "\(timestamp) \(line)\n"
        guard let data = formatted.data(using: .utf8) else { return }
        let fileManager = FileManager.default
        if !fileManager.fileExists(atPath: logFileUrl.path) {
            fileManager.createFile(
                atPath: logFileUrl.path,
                contents: data,
                attributes: [.posixPermissions: NSNumber(value: 0o600)]
            )
            return
        }
        if let handle = try? FileHandle(forWritingTo: logFileUrl) {
            defer { try? handle.close() }
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: data)
        }
    }
}
