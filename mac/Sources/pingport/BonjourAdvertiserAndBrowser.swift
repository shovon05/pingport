import Foundation
import PingPortProtocol

/// Advertises `_pingport._tcp.` on the LAN with no pair identifier, secret, or TXT records.
final class BonjourAdvertiser: NSObject, NetServiceDelegate, @unchecked Sendable {
    private var service: NetService?

    func start(port: UInt16) {
        stop()
        let serviceName = Host.current().localizedName ?? "Mac"
        let netService = NetService(
            domain: "local.",
            type: ProtocolConstants.bonjourServiceType + ".",
            name: serviceName,
            port: Int32(port)
        )
        netService.delegate = self
        netService.publish()
        self.service = netService
    }

    func stop() {
        service?.stop()
        service = nil
    }

    func netServiceDidPublish(_ sender: NetService) {
        AgentPaths.appendLog("bonjour published: \(sender.type) port=\(sender.port)")
    }

    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        AgentPaths.appendLog("bonjour publish failed: \(errorDict)")
    }
}
