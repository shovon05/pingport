import Foundation

enum AgentPaths {
    static let launchAgentLabel = "com.shovon05.pingport"
    static let homeDirectory = FileManager.default.homeDirectoryForCurrentUser
    private static let maximumLogBytes: UInt64 = 256 * 1024
    private static let retainLogBytes: Int = 128 * 1024
    private static let logLock = NSLock()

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

    static func appendLog(_ line: String) {
        logLock.lock()
        defer { logLock.unlock() }

        let timestamp = Date().ISO8601Format()
        let formatted = "\(timestamp) \(line)\n"
        guard let data = formatted.data(using: .utf8) else { return }
        let fileManager = FileManager.default
        if !fileManager.fileExists(atPath: dataDirectory.path) {
            try? ensurePrivateDirectories()
        }
        if !fileManager.fileExists(atPath: logFileUrl.path) {
            fileManager.createFile(
                atPath: logFileUrl.path,
                contents: data,
                attributes: [.posixPermissions: NSNumber(value: 0o600)]
            )
            return
        }

        // Rotate once when log exceeds 256 KB to prevent unbounded SSD growth.
        if let attributes = try? fileManager.attributesOfItem(atPath: logFileUrl.path),
           let size = attributes[.size] as? UInt64,
           size > maximumLogBytes,
           let existing = try? Data(contentsOf: logFileUrl) {
            var tail = Data(existing.suffix(retainLogBytes))
            tail.append(data)
            try? tail.write(to: logFileUrl, options: [.atomic])
            try? fileManager.setAttributes(
                [.posixPermissions: NSNumber(value: 0o600)],
                ofItemAtPath: logFileUrl.path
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
