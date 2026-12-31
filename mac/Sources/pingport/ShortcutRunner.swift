import Foundation
import PingPortProtocol

/// Runs "PingPort On" / "PingPort Off" serially and suppresses matching echo reports.
final class ShortcutRunner: @unchecked Sendable {
    static let onShortcutName = "PingPort On"
    static let offShortcutName = "PingPort Off"

    /// A stuck shortcut would block every later one, so it is stopped and reported as failed.
    private static let shortcutTimeoutSeconds: TimeInterval = 20

    private let executionQueue = DispatchQueue(label: "com.shovon05.pingport.shortcuts")
    let echoFilter = EchoFilter()

    static func shortcutStatus() -> (hasOn: Bool, hasOff: Bool) {
        let process = Process()
        let pipe = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
        process.arguments = ["list"]
        process.standardOutput = pipe
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
            process.waitUntilExit()
            guard process.terminationStatus == 0 else { return (false, false) }
            let output = String(data: pipe.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
            let names = Set(output.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) })
            return (names.contains(onShortcutName), names.contains(offShortcutName))
        } catch {
            return (false, false)
        }
    }

    func applyDnd(isDndOn: Bool, completion: (@Sendable (Bool) -> Void)? = nil) {
        executionQueue.async { [weak self] in
            guard let self else { return }
            let shortcutName = isDndOn ? Self.onShortcutName : Self.offShortcutName
            self.echoFilter.beginApplying(targetIsDndOn: isDndOn)
            defer { self.echoFilter.endApplying() }

            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
            process.arguments = ["run", shortcutName]
            process.standardOutput = FileHandle.nullDevice
            process.standardError = FileHandle.nullDevice

            do {
                guard try process.runAndWait(timeoutSeconds: Self.shortcutTimeoutSeconds) else {
                    AgentPaths.appendLog("shortcut timed out: \(shortcutName)")
                    completion?(false)
                    return
                }
                let succeeded = process.terminationStatus == 0
                if !succeeded {
                    AgentPaths.appendLog("shortcut failed: \(shortcutName) exit=\(process.terminationStatus)")
                } else {
                    AgentPaths.appendLog("shortcut applied: \(shortcutName)")
                }
                completion?(succeeded)
            } catch {
                AgentPaths.appendLog("shortcut error: \(shortcutName) \(error.localizedDescription)")
                completion?(false)
            }
        }
    }
}
