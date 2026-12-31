import AppKit
import Foundation
import Network

/// Event-driven monitor for Mac wake and genuine network interface transitions (no polling, no timers).
/// Deduplicates identical NWPathMonitor callbacks so idle Macs never spam recovery sends.
final class SystemEventMonitor: @unchecked Sendable {
    private struct PathSignature: Equatable {
        let status: NWPath.Status
        let interfaceName: String
        let isExpensive: Bool
    }

    private let pathMonitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "com.shovon05.pingport.events")
    private var wakeObserver: NSObjectProtocol?
    private let onRecoveryEvent: @Sendable (String) -> Void
    private var lastSignature: PathSignature?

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
            let primaryInterface = path.availableInterfaces.first?.name ?? "none"
            let signature = PathSignature(
                status: path.status,
                interfaceName: primaryInterface,
                isExpensive: path.isExpensive
            )
            let previous = self.lastSignature
            self.lastSignature = signature
            guard let previous, previous != signature, path.status == .satisfied else {
                return
            }
            self.onRecoveryEvent("network-change")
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
