import AppKit
import Foundation
import Network

/// Event-driven monitor for Mac wake and network path changes (no polling, no timers).
final class SystemEventMonitor: @unchecked Sendable {
    private let pathMonitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "com.shovon05.pingport.events")
    private var wakeObserver: NSObjectProtocol?
    private let onRecoveryEvent: @Sendable (String) -> Void
    private var lastPathStatus: NWPath.Status?

    init(onRecoveryEvent: @escaping @Sendable (String) -> Void) {
        self.onRecoveryEvent = onRecoveryEvent
    }

    func start() {
        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.onRecoveryEvent("mac-wake")
        }

        pathMonitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let previous = self.lastPathStatus
            self.lastPathStatus = path.status
            if path.status == .satisfied && previous != nil {
                self.onRecoveryEvent("network-change")
            }
        }
        pathMonitor.start(queue: monitorQueue)
    }

    func stop() {
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
            self.wakeObserver = nil
        }
        pathMonitor.cancel()
    }
}
