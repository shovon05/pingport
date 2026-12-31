import Darwin
import Foundation

/// Local Unix domain socket server inside a 0700 directory for CLI -> LaunchAgent commands.
final class UnixControlSocketServer: @unchecked Sendable {
    private let socketPath: String
    private let handler: @Sendable (String) -> String
    private var listeningDescriptor: Int32 = -1
    private let queue = DispatchQueue(label: "com.shovon05.pingport.control-socket")
    private var isStopped = false

    init(socketPath: String, handler: @escaping @Sendable (String) -> String) {
        self.socketPath = socketPath
        self.handler = handler
    }

    func start() throws {
        try AgentPaths.ensurePrivateDirectories()
        unlink(socketPath)

        let descriptor = socket(AF_UNIX, SOCK_STREAM, 0)
        guard descriptor >= 0 else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        let pathBytes = socketPath.utf8CString
        guard pathBytes.count <= MemoryLayout.size(ofValue: address.sun_path) else {
            close(descriptor)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(ENAMETOOLONG))
        }
        withUnsafeMutablePointer(to: &address.sun_path) { pointer in
            pointer.withMemoryRebound(to: CChar.self, capacity: pathBytes.count) { target in
                _ = pathBytes.withUnsafeBufferPointer { source in
                    memcpy(target, source.baseAddress, source.count)
                }
            }
        }

        let bindResult = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                Darwin.bind(descriptor, socketAddress, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        guard bindResult == 0 else {
            close(descriptor)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        chmod(socketPath, 0o600)
        guard listen(descriptor, 8) == 0 else {
            close(descriptor)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        listeningDescriptor = descriptor
        queue.async { [weak self] in
            self?.acceptLoop()
        }
    }

    func stop() {
        isStopped = true
        if listeningDescriptor >= 0 {
            close(listeningDescriptor)
            listeningDescriptor = -1
        }
        unlink(socketPath)
    }

    private func acceptLoop() {
        while !isStopped && listeningDescriptor >= 0 {
            let client = accept(listeningDescriptor, nil, nil)
            if client < 0 {
                if isStopped { break }
                continue
            }
            defer { close(client) }
            // Defense-in-depth: reject local connections from any other UID.
            var peerUid: uid_t = 0
            var peerGid: gid_t = 0
            guard getpeereid(client, &peerUid, &peerGid) == 0, peerUid == getuid() else {
                continue
            }
            Self.applyTimeout(descriptor: client, seconds: 3)

            var buffer = [UInt8](repeating: 0, count: 1024)
            let readCount = read(client, &buffer, buffer.count)
            guard readCount > 0 else { continue }
            let command = String(decoding: buffer.prefix(readCount), as: UTF8.self)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let response = handler(command) + "\n"
            response.withCString { pointer in
                _ = write(client, pointer, strlen(pointer))
            }
        }
    }

    private static func applyTimeout(descriptor: Int32, seconds: Int) {
        var timeout = timeval(tv_sec: seconds, tv_usec: 0)
        setsockopt(descriptor, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(descriptor, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
    }
}

enum UnixControlSocketClient {
    /// Returns nil if the agent is not running or did not answer in time.
    static func send(command: String, socketPath: String = AgentPaths.controlSocketPath) -> String? {
        let descriptor = socket(AF_UNIX, SOCK_STREAM, 0)
        guard descriptor >= 0 else { return nil }
        defer { close(descriptor) }

        var timeout = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(descriptor, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(descriptor, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))

        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        let pathBytes = socketPath.utf8CString
        guard pathBytes.count <= MemoryLayout.size(ofValue: address.sun_path) else {
            return nil
        }
        withUnsafeMutablePointer(to: &address.sun_path) { pointer in
            pointer.withMemoryRebound(to: CChar.self, capacity: pathBytes.count) { target in
                _ = pathBytes.withUnsafeBufferPointer { source in
                    memcpy(target, source.baseAddress, source.count)
                }
            }
        }

        let connectResult = withUnsafePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                Darwin.connect(descriptor, socketAddress, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        guard connectResult == 0 else { return nil }

        let payload = command + "\n"
        payload.withCString { pointer in
            _ = write(descriptor, pointer, strlen(pointer))
        }

        var responseData = Data()
        var buffer = [UInt8](repeating: 0, count: 1024)
        while true {
            let count = read(descriptor, &buffer, buffer.count)
            if count <= 0 { break }
            responseData.append(contentsOf: buffer.prefix(count))
        }
        // Every command has a non-empty reply, so an empty one means a timeout or a crash.
        guard !responseData.isEmpty else { return nil }
        return String(data: responseData, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
