import Foundation
import XCTest
@testable import PingPortProtocol

private struct VectorFile: Decodable {
    let pairingSecretHex: String
    let pairingString: String
    let legacyPairingString: String
    let macToPhoneKeyHex: String
    let phoneToMacKeyHex: String
    let vectors: [VectorEntry]
}

private struct VectorEntry: Decodable {
    let name: String
    let sender: UInt8
    let keyDirection: String
    let nonceHex: String
    let type: String
    let isDndOn: Bool
    let stateVersion: Int64
    let messageCounter: Int64
    let plaintextJson: String
    let frameHex: String
}

final class ProtocolVectorTests: XCTestCase {
    private func dataFromHex(_ hex: String) -> Data {
        var bytes: [UInt8] = []
        bytes.reserveCapacity(hex.count / 2)
        var index = hex.startIndex
        while index < hex.endIndex {
            let nextIndex = hex.index(index, offsetBy: 2)
            let byte = UInt8(hex[index..<nextIndex], radix: 16)!
            bytes.append(byte)
            index = nextIndex
        }
        return Data(bytes)
    }

    private func loadVectors() throws -> VectorFile {
        let thisFile = URL(fileURLWithPath: #filePath)
        let repoRoot = thisFile
            .deletingLastPathComponent() // PingPortProtocolTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // mac
            .deletingLastPathComponent() // repo root
        let vectorsUrl = repoRoot.appendingPathComponent("testdata/protocol_vectors.json")
        let jsonData = try Data(contentsOf: vectorsUrl)
        return try JSONDecoder().decode(VectorFile.self, from: jsonData)
    }

    func testSharedProtocolVectorsMatchByteForByte() throws {
        let vectorFile = try loadVectors()
        let secret = dataFromHex(vectorFile.pairingSecretHex)
        let keys = try ProtocolKeys(pairingSecret: secret)

        XCTAssertEqual(keys.macToPhoneKeyData, dataFromHex(vectorFile.macToPhoneKeyHex))
        XCTAssertEqual(keys.phoneToMacKeyData, dataFromHex(vectorFile.phoneToMacKeyHex))

        let pairing = try PairingString.parse(vectorFile.pairingString)
        XCTAssertEqual(pairing.secret, secret)
        XCTAssertEqual(pairing.host, "macbook.local")
        XCTAssertEqual(pairing.port, 47820)
        XCTAssertEqual(pairing.formatted(), vectorFile.pairingString)

        let legacyPairing = try PairingString.parse(vectorFile.legacyPairingString)
        XCTAssertEqual(legacyPairing.secret, secret)
        XCTAssertEqual(legacyPairing.formatted(), vectorFile.pairingString)

        for entry in vectorFile.vectors {
            let key = entry.keyDirection == "macToPhone"
                ? keys.macToPhoneSymmetricKey
                : keys.phoneToMacSymmetricKey
            let messageType = ProtocolMessageType(rawValue: entry.type)!
            let message = try ProtocolMessage(
                type: messageType,
                isDndOn: entry.isDndOn,
                stateVersion: entry.stateVersion,
                messageCounter: entry.messageCounter
            )
            XCTAssertEqual(
                String(data: message.encodeJson(), encoding: .utf8),
                entry.plaintextJson,
                "JSON mismatch for \(entry.name)"
            )

            let encodedFrame = try FrameCodec.encode(
                message: message,
                sender: entry.sender,
                key: key,
                nonce: dataFromHex(entry.nonceHex)
            )
            let expectedFrame = dataFromHex(entry.frameHex)
            XCTAssertEqual(encodedFrame, expectedFrame, "Wire frame mismatch for \(entry.name)")

            let decoded = try FrameCodec.decode(
                frameData: expectedFrame,
                expectedSender: entry.sender,
                key: key,
                lastAcceptedCounter: entry.messageCounter - 1
            )
            XCTAssertEqual(decoded, message, "Decoded message mismatch for \(entry.name)")
        }
    }
}
