import Foundation
import CryptoKit

public enum FrameCodec {
    public static func encode(
        message: ProtocolMessage,
        sender: UInt8,
        key: SymmetricKey,
        nonce: Data? = nil
    ) throws -> Data {
        guard sender == ProtocolConstants.senderMac || sender == ProtocolConstants.senderPhone else {
            throw ProtocolError.unexpectedSender(sender)
        }

        let nonceData = try nonce ?? ProtocolKeys.generateRandomBytes(count: ProtocolConstants.nonceLength)
        guard nonceData.count == ProtocolConstants.nonceLength else {
            throw ProtocolError.invalidNonceLength
        }

        let gcmNonce: AES.GCM.Nonce
        do {
            gcmNonce = try AES.GCM.Nonce(data: nonceData)
        } catch {
            throw ProtocolError.invalidNonceLength
        }

        let associatedData = Data([ProtocolConstants.version, sender])
        let plaintext = message.encodeJson()

        let sealedBox: AES.GCM.SealedBox
        do {
            sealedBox = try AES.GCM.seal(
                plaintext,
                using: key,
                nonce: gcmNonce,
                authenticating: associatedData
            )
        } catch {
            throw ProtocolError.authenticationFailed
        }

        let payloadLength = ProtocolConstants.headerLength
            + ProtocolConstants.nonceLength
            + sealedBox.ciphertext.count
            + sealedBox.tag.count

        guard payloadLength >= ProtocolConstants.minimumPayloadBytes,
              payloadLength <= ProtocolConstants.maximumPayloadBytes else {
            throw ProtocolError.frameTooLarge
        }

        var frame = Data(capacity: ProtocolConstants.lengthPrefixLength + payloadLength)
        let bigEndianLength = UInt16(payloadLength).bigEndian
        withUnsafeBytes(of: bigEndianLength) { bytes in
            frame.append(contentsOf: bytes)
        }
        frame.append(ProtocolConstants.version)
        frame.append(sender)
        frame.append(nonceData)
        frame.append(sealedBox.ciphertext)
        frame.append(sealedBox.tag)

        return frame
    }

    public static func validatePayloadLengthPrefix(_ payloadLength: Int) throws {
        guard payloadLength >= ProtocolConstants.minimumPayloadBytes else {
            throw ProtocolError.frameTooShort
        }
        guard payloadLength <= ProtocolConstants.maximumPayloadBytes else {
            throw ProtocolError.frameTooLarge
        }
    }

    public static func decode(
        frameData: Data,
        expectedSender: UInt8,
        key: SymmetricKey,
        lastAcceptedCounter: Int64
    ) throws -> ProtocolMessage {
        guard frameData.count >= ProtocolConstants.minimumFrameBytes else {
            throw ProtocolError.frameTooShort
        }
        guard frameData.count <= ProtocolConstants.maximumFrameBytes else {
            throw ProtocolError.frameTooLarge
        }

        let bytes = [UInt8](frameData)
        let declaredPayloadLength = (Int(bytes[0]) << 8) | Int(bytes[1])
        try validatePayloadLengthPrefix(declaredPayloadLength)

        guard declaredPayloadLength == frameData.count - ProtocolConstants.lengthPrefixLength else {
            throw ProtocolError.lengthMismatch
        }

        let version = bytes[2]
        guard version == ProtocolConstants.version else {
            throw ProtocolError.unsupportedVersion(version)
        }

        let sender = bytes[3]
        guard sender == expectedSender else {
            throw ProtocolError.unexpectedSender(sender)
        }

        let nonceStart = 4
        let nonceEnd = nonceStart + ProtocolConstants.nonceLength
        let tagStart = bytes.count - ProtocolConstants.authenticationTagLength

        let nonceBytes = Data(bytes[nonceStart..<nonceEnd])
        let ciphertextBytes = Data(bytes[nonceEnd..<tagStart])
        let tagBytes = Data(bytes[tagStart..<bytes.count])
        let associatedData = Data([version, sender])

        let plaintext: Data
        do {
            let gcmNonce = try AES.GCM.Nonce(data: nonceBytes)
            let sealedBox = try AES.GCM.SealedBox(
                nonce: gcmNonce,
                ciphertext: ciphertextBytes,
                tag: tagBytes
            )
            plaintext = try AES.GCM.open(sealedBox, using: key, authenticating: associatedData)
        } catch {
            throw ProtocolError.authenticationFailed
        }

        let message = try ProtocolMessage.decodeJson(plaintext)
        guard message.messageCounter > lastAcceptedCounter else {
            throw ProtocolError.replayedCounter(
                incoming: message.messageCounter,
                lastAccepted: lastAcceptedCounter
            )
        }
        return message
    }
}
