import Foundation
import CryptoKit

public enum ProtocolConstants {
    public static let version: UInt8 = 1
    public static let senderMac: UInt8 = 1
    public static let senderPhone: UInt8 = 2

    // Preserved as "ams-v1" for wire-level cryptographic compatibility with v1 AMS pairings.
    public static let keyDerivationSalt = Data("ams-v1".utf8)
    public static let macToPhoneInfo = Data("mac-to-phone".utf8)
    public static let phoneToMacInfo = Data("phone-to-mac".utf8)

    public static let secretLength = 32
    public static let derivedKeyLength = 32
    public static let nonceLength = 12
    public static let authenticationTagLength = 16
    public static let lengthPrefixLength = 2
    public static let headerLength = 2 // version (1) + sender (1)
    public static let maximumFrameBytes = 65502
    public static let maximumPayloadBytes = maximumFrameBytes - lengthPrefixLength
    public static let minimumPayloadBytes = headerLength + nonceLength + authenticationTagLength
    public static let minimumFrameBytes = lengthPrefixLength + minimumPayloadBytes

    public static let defaultMacPort: UInt16 = 47820
    public static let defaultPhonePort: UInt16 = 47821
    public static let bonjourServiceType = "_pingport._tcp"
    public static let readTimeoutSeconds: Int = 3
    /// One-shot retries after a failed send; a newer send replaces any that are left.
    public static let sendRetryDelaysSeconds: [Int] = [2, 10, 30]
    public static let pairingWindowSeconds: TimeInterval = 120
    public static let macEchoSettleSeconds: TimeInterval = 5
    public static let androidReconcileCooldownMilliseconds: Int64 = 3000
    public static let pairingScheme = "pingport1"
    public static let legacyPairingScheme = "ams1"
}

public enum ProtocolError: Error, Equatable, CustomStringConvertible {
    case invalidSecretLength
    case invalidNonceLength
    case frameTooShort
    case frameTooLarge
    case lengthMismatch
    case unsupportedVersion(UInt8)
    case unexpectedSender(UInt8)
    case authenticationFailed
    case invalidJsonPayload
    case replayedCounter(incoming: Int64, lastAccepted: Int64)
    case invalidPairingString
    case randomGenerationFailed

    public var description: String {
        switch self {
        case .invalidSecretLength: return "Pairing secret must be 32 bytes"
        case .invalidNonceLength: return "Nonce must be 12 bytes"
        case .frameTooShort: return "Frame is shorter than minimum allowed size"
        case .frameTooLarge: return "Frame exceeds 65502-byte maximum"
        case .lengthMismatch: return "Frame length prefix does not match bytes received"
        case .unsupportedVersion(let version): return "Unsupported protocol version: \(version)"
        case .unexpectedSender(let sender): return "Unexpected sender byte: \(sender)"
        case .authenticationFailed: return "AES-256-GCM authentication failed"
        case .invalidJsonPayload: return "Invalid plaintext JSON payload"
        case .replayedCounter(let incoming, let lastAccepted):
            return "Replayed message counter \(incoming) <= \(lastAccepted)"
        case .invalidPairingString: return "Invalid pairing string"
        case .randomGenerationFailed: return "Failed to generate cryptographically secure random bytes"
        }
    }
}

public struct ProtocolKeys: Sendable {
    public let macToPhoneKeyData: Data
    public let phoneToMacKeyData: Data

    public init(pairingSecret: Data) throws {
        guard pairingSecret.count == ProtocolConstants.secretLength else {
            throw ProtocolError.invalidSecretLength
        }
        let inputKey = SymmetricKey(data: pairingSecret)
        let macToPhoneKey = HKDF<SHA256>.deriveKey(
            inputKeyMaterial: inputKey,
            salt: ProtocolConstants.keyDerivationSalt,
            info: ProtocolConstants.macToPhoneInfo,
            outputByteCount: ProtocolConstants.derivedKeyLength
        )
        let phoneToMacKey = HKDF<SHA256>.deriveKey(
            inputKeyMaterial: inputKey,
            salt: ProtocolConstants.keyDerivationSalt,
            info: ProtocolConstants.phoneToMacInfo,
            outputByteCount: ProtocolConstants.derivedKeyLength
        )
        self.macToPhoneKeyData = macToPhoneKey.withUnsafeBytes { Data($0) }
        self.phoneToMacKeyData = phoneToMacKey.withUnsafeBytes { Data($0) }
    }

    public var macToPhoneSymmetricKey: SymmetricKey {
        SymmetricKey(data: macToPhoneKeyData)
    }

    public var phoneToMacSymmetricKey: SymmetricKey {
        SymmetricKey(data: phoneToMacKeyData)
    }

    public static func generateRandomBytes(count: Int) throws -> Data {
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        guard status == errSecSuccess else {
            throw ProtocolError.randomGenerationFailed
        }
        return Data(bytes)
    }
}
