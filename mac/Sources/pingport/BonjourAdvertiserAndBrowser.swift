import Darwin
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

/// Event-driven, one-shot Bonjour resolver used only when a direct Mac -> Phone send fails
/// (for example when the phone's DHCP IP changed or an IPv6 link-local address went stale).
/// Stops immediately after resolving or timing out (no held browsing or polling).
final class BonjourPeerResolver: NSObject, NetServiceBrowserDelegate, NetServiceDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var browser: NetServiceBrowser?
    private var resolvingService: NetService?
    private var semaphore: DispatchSemaphore?
    private var resolvedEndpoint: (host: String, port: UInt16)?

    static func resolveOnce(timeoutSeconds: TimeInterval = 2.0) -> (host: String, port: UInt16)? {
        let resolver = BonjourPeerResolver()
        return resolver.run(timeoutSeconds: timeoutSeconds)
    }

    private func run(timeoutSeconds: TimeInterval) -> (host: String, port: UInt16)? {
        let sem = DispatchSemaphore(value: 0)
        semaphore = sem

        DispatchQueue.main.async { [weak self] in
            guard let self else {
                sem.signal()
                return
            }
            let browser = NetServiceBrowser()
            browser.delegate = self
            self.lock.lock()
            self.browser = browser
            self.lock.unlock()
            browser.searchForServices(ofType: ProtocolConstants.bonjourServiceType + ".", inDomain: "local.")
        }

        _ = sem.wait(timeout: .now() + timeoutSeconds)

        DispatchQueue.main.async { [weak self] in
            self?.stop()
        }
        lock.lock()
        defer { lock.unlock() }
        return resolvedEndpoint
    }

    private func stop() {
        lock.lock()
        let b = browser
        let s = resolvingService
        browser = nil
        resolvingService = nil
        lock.unlock()
        s?.stop()
        b?.stop()
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        let localName = Host.current().localizedName ?? ""
        if !localName.isEmpty && service.name == localName {
            return
        }
        lock.lock()
        if resolvingService != nil {
            lock.unlock()
            return
        }
        resolvingService = service
        lock.unlock()
        service.delegate = self
        service.resolve(withTimeout: 1.5)
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard sender.port > 0, let addresses = sender.addresses else {
            semaphore?.signal()
            return
        }
        var ipv4Match: String?
        var ipv6Fallback: String?
        for addressData in addresses {
            addressData.withUnsafeBytes { rawBuffer in
                guard let base = rawBuffer.baseAddress else { return }
                let sockaddrPtr = base.assumingMemoryBound(to: sockaddr.self)
                if sockaddrPtr.pointee.sa_family == sa_family_t(AF_INET) {
                    var addr = base.assumingMemoryBound(to: sockaddr_in.self).pointee
                    var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                    if inet_ntop(AF_INET, &addr.sin_addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil {
                        ipv4Match = String(decoding: buf.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
                    }
                } else if sockaddrPtr.pointee.sa_family == sa_family_t(AF_INET6), ipv6Fallback == nil {
                    var addr = base.assumingMemoryBound(to: sockaddr_in6.self).pointee
                    var buf = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
                    if inet_ntop(AF_INET6, &addr.sin6_addr, &buf, socklen_t(INET6_ADDRSTRLEN)) != nil {
                        let text = String(decoding: buf.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
                        if !text.hasPrefix("fe80:") {
                            ipv6Fallback = text
                        }
                    }
                }
            }
        }
        if let chosen = ipv4Match ?? ipv6Fallback {
            lock.lock()
            resolvedEndpoint = (chosen, UInt16(sender.port))
            lock.unlock()
        }
        semaphore?.signal()
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        semaphore?.signal()
    }
}
