import Foundation

public struct PairingString: Equatable, Sendable {
    public let secret: Data
    public let host: String
    public let port: UInt16

    public init(secret: Data, host: String, port: UInt16) throws {
        guard secret.count == ProtocolConstants.secretLength else {
            throw ProtocolError.invalidSecretLength
        }
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedHost.isEmpty, port > 0 else {
            throw ProtocolError.invalidPairingString
        }
        self.secret = secret
        self.host = trimmedHost
        self.port = port
    }

    public func formatted() -> String {
        let encodedSecret = Self.base64UrlEncode(secret)
        return "\(ProtocolConstants.pairingScheme):\(encodedSecret):\(host):\(port)"
    }

    public static func parse(_ rawValue: String) throws -> PairingString {
        let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        let primaryPrefix = ProtocolConstants.pairingScheme + ":"
        let legacyPrefix = ProtocolConstants.legacyPairingScheme + ":"
        let remainder: String
        if trimmed.hasPrefix(primaryPrefix) {
            remainder = String(trimmed.dropFirst(primaryPrefix.count))
        } else if trimmed.hasPrefix(legacyPrefix) {
            // Backward compatibility with legacy AMS pairing strings.
            remainder = String(trimmed.dropFirst(legacyPrefix.count))
        } else {
            throw ProtocolError.invalidPairingString
        }
        guard let firstColon = remainder.firstIndex(of: ":") else {
            throw ProtocolError.invalidPairingString
        }
        let secretPart = String(remainder[..<firstColon])
        let hostAndPortPart = String(remainder[remainder.index(after: firstColon)...])

        guard let lastColon = hostAndPortPart.lastIndex(of: ":") else {
            throw ProtocolError.invalidPairingString
        }
        var hostPart = String(hostAndPortPart[..<lastColon])
        let portPart = String(hostAndPortPart[hostAndPortPart.index(after: lastColon)...])

        if hostPart.hasPrefix("[") && hostPart.hasSuffix("]") {
            hostPart = String(hostPart.dropFirst().dropLast())
        }

        guard let portInt = UInt16(portPart), portInt > 0 else {
            throw ProtocolError.invalidPairingString
        }
        guard let decodedSecret = base64UrlDecode(secretPart),
              decodedSecret.count == ProtocolConstants.secretLength else {
            throw ProtocolError.invalidPairingString
        }
        return try PairingString(secret: decodedSecret, host: hostPart, port: portInt)
    }

    public static func base64UrlEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func base64UrlDecode(_ string: String) -> Data? {
        guard !string.isEmpty else { return nil }
        var base64 = string
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let remainder = base64.count % 4
        if remainder == 1 {
            return nil
        }
        if remainder > 0 {
            base64.append(String(repeating: "=", count: 4 - remainder))
        }
        return Data(base64Encoded: base64)
    }
}
