import Darwin
import Foundation

extension Process {
    /// Starts the process and waits for it to exit. Returns false if it was still running after
    /// `timeoutSeconds` and had to be stopped (SIGTERM, then SIGKILL if that is ignored).
    func runAndWait(timeoutSeconds: TimeInterval) throws -> Bool {
        let exited = DispatchSemaphore(value: 0)
        terminationHandler = { _ in exited.signal() }
        try run()
        if exited.wait(timeout: .now() + timeoutSeconds) == .success { return true }
        terminate()
        if exited.wait(timeout: .now() + 2) == .timedOut {
            kill(processIdentifier, SIGKILL)
            _ = exited.wait(timeout: .now() + 2)
        }
        return false
    }
}
