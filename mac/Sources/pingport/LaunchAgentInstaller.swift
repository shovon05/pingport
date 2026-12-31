import Foundation

enum LaunchAgentInstaller {
    static func install() throws {
        try AgentPaths.ensurePrivateDirectories()
        let fileManager = FileManager.default
        let launchAgentsDirectory = AgentPaths.launchAgentPlistUrl.deletingLastPathComponent()
        if !fileManager.fileExists(atPath: launchAgentsDirectory.path) {
            try fileManager.createDirectory(at: launchAgentsDirectory, withIntermediateDirectories: true)
        }

        let currentExecutable = CommandLine.arguments[0]
        let executablePath = fileManager.fileExists(atPath: AgentPaths.installedBinaryUrl.path)
            ? AgentPaths.installedBinaryUrl.path
            : URL(fileURLWithPath: currentExecutable).standardizedFileURL.path

        LegacyMigration.migrateStateIfNeeded()
        LegacyMigration.migrateKeychainSecretIfNeeded()
        LegacyMigration.warnIfLegacyLaunchAgentExists()

        let plist: [String: Any] = [
            "Label": AgentPaths.launchAgentLabel,
            "ProgramArguments": [executablePath, "run"],
            "RunAtLoad": true,
            "KeepAlive": true,
            "StandardOutPath": AgentPaths.logFileUrl.path,
            "StandardErrorPath": AgentPaths.logFileUrl.path
        ]

        let data = try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
        try data.write(to: AgentPaths.launchAgentPlistUrl, options: [.atomic])

        _ = runLaunchctl(arguments: ["unload", AgentPaths.launchAgentPlistUrl.path])
        let loadStatus = runLaunchctl(arguments: ["load", AgentPaths.launchAgentPlistUrl.path])
        if loadStatus != 0 {
            throw NSError(
                domain: "com.shovon05.pingport",
                code: Int(loadStatus),
                userInfo: [NSLocalizedDescriptionKey: "launchctl load exited with status \(loadStatus)"]
            )
        }
    }

    static func uninstall() {
        _ = runLaunchctl(arguments: ["unload", AgentPaths.launchAgentPlistUrl.path])
        try? FileManager.default.removeItem(at: AgentPaths.launchAgentPlistUrl)
    }

    private static func runLaunchctl(arguments: [String]) -> Int32 {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/launchctl")
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
            process.waitUntilExit()
            return process.terminationStatus
        } catch {
            return -1
        }
    }
}
