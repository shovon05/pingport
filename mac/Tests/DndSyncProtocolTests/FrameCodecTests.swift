import Foundation
import XCTest
@testable import DndSyncProtocol

final class FrameCodecTests: XCTestCase {
    private func makeKeys() throws -> ProtocolKeys {
        try ProtocolKeys(pairingSecret: Data((0..<32).map { UInt8($0) }))
    }

    func testTamperedByteRejected() throws {
        let keys = try makeKeys()
        let message = try ProtocolMessage(type: .state, isDndOn: true, stateVersion: 1, messageCounter: 1)
        var frame = try FrameCodec.encode(message: message, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)

        // Flip a ciphertext byte
        frame[frame.count - 20] ^= 0x01
        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: frame,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 0
            )
        )
    }

    func testTamperedHeaderAadRejected() throws {
        let keys = try makeKeys()
        let message = try ProtocolMessage(type: .state, isDndOn: true, stateVersion: 1, messageCounter: 1)
        var frame = try FrameCodec.encode(message: message, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)

        frame[2] = 2 // change version
        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: frame,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 0
            )
        )

        var senderTampered = try FrameCodec.encode(message: message, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)
        senderTampered[3] = ProtocolConstants.senderPhone
        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: senderTampered,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 0
            )
        )
    }

    func testWrongKeyRejected() throws {
        let keysA = try makeKeys()
        let keysB = try ProtocolKeys(pairingSecret: Data((1..<33).map { UInt8($0) }))
        let message = try ProtocolMessage(type: .state, isDndOn: false, stateVersion: 2, messageCounter: 4)
        let frame = try FrameCodec.encode(message: message, sender: ProtocolConstants.senderPhone, key: keysA.phoneToMacSymmetricKey)

        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: frame,
                expectedSender: ProtocolConstants.senderPhone,
                key: keysB.phoneToMacSymmetricKey,
                lastAcceptedCounter: 0
            )
        )
    }

    func testReplayedAndEqualCounterRejected() throws {
        let keys = try makeKeys()
        let message = try ProtocolMessage(type: .state, isDndOn: true, stateVersion: 3, messageCounter: 10)
        let frame = try FrameCodec.encode(message: message, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)

        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: frame,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 10
            )
        ) { error in
            XCTAssertEqual(error as? ProtocolError, .replayedCounter(incoming: 10, lastAccepted: 10))
        }

        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: frame,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 11
            )
        )
    }

    func testOversizedAndUndersizedFramesRejected() throws {
        let keys = try makeKeys()
        XCTAssertThrowsError(
            try FrameCodec.validatePayloadLengthPrefix(ProtocolConstants.maximumPayloadBytes + 1)
        )
        XCTAssertThrowsError(
            try FrameCodec.validatePayloadLengthPrefix(ProtocolConstants.minimumPayloadBytes - 1)
        )

        let oversized = Data(repeating: 0, count: ProtocolConstants.maximumFrameBytes + 1)
        XCTAssertThrowsError(
            try FrameCodec.decode(
                frameData: oversized,
                expectedSender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey,
                lastAcceptedCounter: 0
            )
        ) { error in
            XCTAssertEqual(error as? ProtocolError, .frameTooLarge)
        }
    }

    func testStrictJsonRejectsUnknownOrCoercedFields() {
        XCTAssertThrowsError(try ProtocolMessage.decodeJson(Data("{\"type\":\"state\",\"isDndOn\":1,\"stateVersion\":1,\"messageCounter\":1}".utf8)))
        XCTAssertThrowsError(try ProtocolMessage.decodeJson(Data("{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1.0,\"messageCounter\":1}".utf8)))
        XCTAssertThrowsError(try ProtocolMessage.decodeJson(Data("{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":1,\"extra\":0}".utf8)))
        XCTAssertThrowsError(try ProtocolMessage.decodeJson(Data("{\"type\":\"ping\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":1}".utf8)))
        XCTAssertThrowsError(try ProtocolMessage.decodeJson(Data("{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":0}".utf8)))
    }

    func testPairingStringRoundTripAndIpv6() throws {
        let secret = Data((0..<32).map { UInt8(255 - $0) })
        let pairing = try PairingString(secret: secret, host: "shovons-mac.local", port: 47820)
        let parsed = try PairingString.parse(pairing.formatted())
        XCTAssertEqual(parsed, pairing)

        let ipv6 = try PairingString.parse("dndsync1:\(PairingString.base64UrlEncode(secret)):[fe80::1]:47820")
        XCTAssertEqual(ipv6.host, "fe80::1")
        XCTAssertEqual(ipv6.port, 47820)

        XCTAssertThrowsError(try PairingString.parse("dndsync2:bad:host:47820"))
        XCTAssertThrowsError(try PairingString.parse("dndsync1:\(PairingString.base64UrlEncode(Data([1, 2, 3]))):host:47820"))
        XCTAssertThrowsError(try PairingString.parse("dndsync1:\(PairingString.base64UrlEncode(secret)):host:99999"))
    }
}
