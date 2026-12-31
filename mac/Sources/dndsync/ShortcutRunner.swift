import Foundation
import DndSyncProtocol

/// Runs "DndSync On" / "DndSync Off" serially and suppresses matching echo reports.
final class ShortcutRunner: @unchecked Sendable {
    private let executionQueue = DispatchQueue(label: "com.mac.dndsync.shortcuts")
    let echoFilter = EchoFilter()

    func applyDnd(isDndOn: Bool, completion: (@Sendable (Bool) -> Void)? = nil) {
        executionQueue.async { [weak self] in
            guard let self else { return }
            let shortcutName = isDndOn ? "DndSync On" : "DndSync Off"
            self.echoFilter.beginApplying(targetIsDndOn: isDndOn)
            defer { self.echoFilter.endApplying() }

            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
            process.arguments = ["run", shortcutName]
            process.standardOutput = FileHandle.nullDevice
            process.standardError = FileHandle.nullDevice

            do {
                try process.run()
                process.waitUntilExit()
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
