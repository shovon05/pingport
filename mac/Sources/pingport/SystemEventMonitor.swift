import AppKit
import Foundation
import Network
import PingPortProtocol

/// Event-driven monitor for Mac wake and network path changes (no polling, no timers).
final class SystemEventMonitor: @unchecked Sendable {
    private let pathMonitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "com.shovon05.pingport.events")
    private var wakeObserver: NSObjectProtocol?
    private let onRecoveryEvent: @Sendable (String) -> Void
    private var changeFilter = NetworkChangeFilter()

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
            if let reason = self.changeFilter.syncReason(signature: Self.signature(of: path)) {
                self.onRecoveryEvent(reason)
            }
        }
        pathMonitor.start(queue: monitorQueue)
    }

    /// Interfaces plus gateways. IPv6 gateways come and go on a stable network, so they only
    /// count when there is no IPv4 gateway.
    private static func signature(of path: NWPath) -> String? {
        guard path.status == .satisfied else { return nil }
        let interfaces = Set(path.availableInterfaces.map(\.name)).sorted()
        let ipv4Gateways = path.gateways.filter {
            if case .hostPort(host: .ipv4, port: _) = $0 { return true }
            return false
        }
        let gateways = (ipv4Gateways.isEmpty ? path.gateways : ipv4Gateways).map { "\($0)" }
        return (interfaces + ["|"] + Set(gateways).sorted()).joined(separator: ",")
    }

    func stop() {
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
            self.wakeObserver = nil
        }
        pathMonitor.cancel()
    }
}
