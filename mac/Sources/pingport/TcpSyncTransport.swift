import Darwin
import Foundation
import PingPortProtocol

/// Single-connection-at-a-time TCP server and short-lived client using 3-second timeouts.
final class TcpSyncServer: @unchecked Sendable {
    private let port: UInt16
    private let connectionHandler: @Sendable (Data, String) -> Data?
    private let acceptQueue = DispatchQueue(label: "com.shovon05.pingport.tcp-server")
    private var listeningDescriptor: Int32 = -1
    private var isStopped = false

    init(port: UInt16, connectionHandler: @escaping @Sendable (Data, String) -> Data?) {
        self.port = port
        self.connectionHandler = connectionHandler
    }

    func start() throws {
        let descriptor = socket(AF_INET6, SOCK_STREAM, 0)
        guard descriptor >= 0 else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        var reuseAddress: Int32 = 1
        setsockopt(descriptor, SOL_SOCKET, SO_REUSEADDR, &reuseAddress, socklen_t(MemoryLayout<Int32>.size))
        // Allow dual-stack IPv4 + IPv6 connections on a single listening socket.
        var ipv6Only: Int32 = 0
        setsockopt(descriptor, IPPROTO_IPV6, IPV6_V6ONLY, &ipv6Only, socklen_t(MemoryLayout<Int32>.size))

        var address = sockaddr_in6()
        address.sin6_family = sa_family_t(AF_INET6)
        address.sin6_port = port.bigEndian
        address.sin6_addr = in6addr_any

        let bindResult = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                Darwin.bind(descriptor, socketAddress, socklen_t(MemoryLayout<sockaddr_in6>.size))
            }
        }
        guard bindResult == 0 else {
            close(descriptor)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        guard listen(descriptor, 16) == 0 else {
            close(descriptor)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        listeningDescriptor = descriptor
        acceptQueue.async { [weak self] in
            self?.acceptLoop()
        }
    }

    func stop() {
        isStopped = true
        if listeningDescriptor >= 0 {
            close(listeningDescriptor)
            listeningDescriptor = -1
        }
    }

    private func acceptLoop() {
        while !isStopped && listeningDescriptor >= 0 {
            var peerAddress = sockaddr_storage()
            var peerLength = socklen_t(MemoryLayout<sockaddr_storage>.size)
            let client = withUnsafeMutablePointer(to: &peerAddress) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                    accept(listeningDescriptor, socketAddress, &peerLength)
                }
            }
            if client < 0 {
                if isStopped { break }
                if errno != EINTR {
                    // Prevent CPU spin if accept() fails persistently.
                    usleep(50_000)
                }
                continue
            }
            handleSingleConnection(descriptor: client, peerAddress: peerAddress)
        }
    }

    private func handleSingleConnection(descriptor: Int32, peerAddress: sockaddr_storage) {
        defer { close(descriptor) }
        TcpSocketIO.applyOptions(descriptor: descriptor, receiveTimeoutSeconds: 1)
        guard let frameData = TcpSocketIO.readOneFrame(descriptor: descriptor) else {
            // Silent close on malformed, oversized, or timed-out input.
            return
        }
        let remoteIp = TcpSocketIO.formatAddress(peerAddress) ?? ""
        if let responseFrame = connectionHandler(frameData, remoteIp) {
            _ = TcpSocketIO.writeAll(descriptor: descriptor, data: responseFrame)
        }
    }
}

enum TcpSyncClient {
    static func exchange(host: String, port: UInt16, outgoingFrame: Data) -> Data? {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM

        var resultList: UnsafeMutablePointer<addrinfo>?
        let status = getaddrinfo(host, String(port), &hints, &resultList)
        guard status == 0, let firstResult = resultList else {
            return nil
        }
        defer { freeaddrinfo(firstResult) }

        var candidate: UnsafeMutablePointer<addrinfo>? = firstResult
        while let current = candidate {
            let descriptor = socket(current.pointee.ai_family, current.pointee.ai_socktype, current.pointee.ai_protocol)
            if descriptor >= 0 {
                TcpSocketIO.applyOptions(
                    descriptor: descriptor,
                    receiveTimeoutSeconds: ProtocolConstants.readTimeoutSeconds
                )
                if TcpSocketIO.connectWithTimeout(
                    descriptor: descriptor,
                    address: current.pointee.ai_addr,
                    addressLength: current.pointee.ai_addrlen,
                    seconds: ProtocolConstants.readTimeoutSeconds
                ) {
                    defer { close(descriptor) }
                    guard TcpSocketIO.writeAll(descriptor: descriptor, data: outgoingFrame) else {
                        return nil
                    }
                    return TcpSocketIO.readOneFrame(descriptor: descriptor)
                }
                close(descriptor)
            }
            candidate = current.pointee.ai_next
        }
        return nil
    }
}

enum TcpSocketIO {
    static func applyOptions(descriptor: Int32, receiveTimeoutSeconds: Int) {
        var receiveTimeout = timeval(tv_sec: receiveTimeoutSeconds, tv_usec: 0)
        var sendTimeout = timeval(tv_sec: ProtocolConstants.readTimeoutSeconds, tv_usec: 0)
        setsockopt(descriptor, SOL_SOCKET, SO_RCVTIMEO, &receiveTimeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(descriptor, SOL_SOCKET, SO_SNDTIMEO, &sendTimeout, socklen_t(MemoryLayout<timeval>.size))
        var noSigPipe: Int32 = 1
        setsockopt(descriptor, SOL_SOCKET, SO_NOSIGPIPE, &noSigPipe, socklen_t(MemoryLayout<Int32>.size))
        var noDelay: Int32 = 1
        setsockopt(descriptor, IPPROTO_TCP, TCP_NODELAY, &noDelay, socklen_t(MemoryLayout<Int32>.size))
    }

    /// SO_SNDTIMEO does not bound connect() on macOS, so connect non-blocking and poll.
    static func connectWithTimeout(
        descriptor: Int32,
        address: UnsafePointer<sockaddr>,
        addressLength: socklen_t,
        seconds: Int
    ) -> Bool {
        let flags = fcntl(descriptor, F_GETFL, 0)
        guard flags >= 0, fcntl(descriptor, F_SETFL, flags | O_NONBLOCK) == 0 else { return false }

        if connect(descriptor, address, addressLength) != 0 {
            guard errno == EINPROGRESS else { return false }
            var pollDescriptor = pollfd(fd: descriptor, events: Int16(POLLOUT), revents: 0)
            guard poll(&pollDescriptor, 1, Int32(seconds * 1000)) == 1 else { return false }
            var socketError: Int32 = 0
            var length = socklen_t(MemoryLayout<Int32>.size)
            guard getsockopt(descriptor, SOL_SOCKET, SO_ERROR, &socketError, &length) == 0,
                  socketError == 0 else { return false }
        }
        return fcntl(descriptor, F_SETFL, flags) == 0
    }

    static func readOneFrame(descriptor: Int32) -> Data? {
        guard let prefix = readFully(descriptor: descriptor, count: ProtocolConstants.lengthPrefixLength) else {
            return nil
        }
        let payloadLength = (Int(prefix[0]) << 8) | Int(prefix[1])
        guard (try? FrameCodec.validatePayloadLengthPrefix(payloadLength)) != nil else {
            return nil
        }
        // Allow full read timeout once a valid length prefix arrives.
        applyOptions(descriptor: descriptor, receiveTimeoutSeconds: ProtocolConstants.readTimeoutSeconds)
        guard let payload = readFully(descriptor: descriptor, count: payloadLength) else {
            return nil
        }
        var complete = Data(capacity: ProtocolConstants.lengthPrefixLength + payloadLength)
        complete.append(contentsOf: prefix)
        complete.append(contentsOf: payload)
        return complete
    }

    static func writeAll(descriptor: Int32, data: Data) -> Bool {
        data.withUnsafeBytes { rawBuffer in
            guard let baseAddress = rawBuffer.baseAddress else { return false }
            var totalSent = 0
            while totalSent < data.count {
                let sent = send(descriptor, baseAddress.advanced(by: totalSent), data.count - totalSent, 0)
                if sent <= 0 {
                    return false
                }
                totalSent += sent
            }
            return true
        }
    }

    static func formatAddress(_ storage: sockaddr_storage) -> String? {
        var copy = storage
        let storageLength = socklen_t(storage.ss_len)
        var hostBuffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        let result = withUnsafePointer(to: &copy) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                getnameinfo(
                    socketAddress,
                    storageLength,
                    &hostBuffer,
                    socklen_t(hostBuffer.count),
                    nil,
                    0,
                    NI_NUMERICHOST
                )
            }
        }
        guard result == 0 else { return nil }
        let utf8Bytes = hostBuffer.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }
        let formatted = String(decoding: utf8Bytes, as: UTF8.self)
        if formatted.hasPrefix("::ffff:") {
            return String(formatted.dropFirst("::ffff:".count))
        }
        return formatted
    }

    private static func readFully(descriptor: Int32, count: Int) -> [UInt8]? {
        var buffer = [UInt8](repeating: 0, count: count)
        var offset = 0
        while offset < count {
            let received = recv(descriptor, &buffer[offset], count - offset, 0)
            if received <= 0 {
                return nil
            }
            offset += received
        }
        return buffer
    }
}
