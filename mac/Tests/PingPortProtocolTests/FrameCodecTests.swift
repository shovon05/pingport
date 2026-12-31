import Foundation
import XCTest
@testable import PingPortProtocol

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

        let ipv6 = try PairingString.parse("pingport1:\(PairingString.base64UrlEncode(secret)):[fe80::1]:47820")
        XCTAssertEqual(ipv6.host, "fe80::1")
        XCTAssertEqual(ipv6.port, 47820)

        let legacyAms = try PairingString.parse("ams1:\(PairingString.base64UrlEncode(secret)):shovons-mac.local:47820")
        XCTAssertEqual(legacyAms.secret, secret)
        XCTAssertTrue(legacyAms.formatted().hasPrefix("pingport1:"))

        XCTAssertThrowsError(try PairingString.parse("pingport2:bad:host:47820"))
        XCTAssertThrowsError(try PairingString.parse("pingport1:\(PairingString.base64UrlEncode(Data([1, 2, 3]))):host:47820"))
        XCTAssertThrowsError(try PairingString.parse("pingport1:\(PairingString.base64UrlEncode(secret)):host:99999"))
    }

    func testNotificationMessagesRoundTrip() throws {
        let keys = try makeKeys()
        let posted = try ProtocolMessage.notificationPosted(
            messageCounter: 1,
            notificationId: "0|com.example.chat|42",
            appName: "Messages",
            title: "Alice",
            text: "Hello \"world\"\nline 2",
            hasReplyAction: true
        )
        let postedFrame = try FrameCodec.encode(message: posted, sender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey)
        let decodedPosted = try FrameCodec.decode(frameData: postedFrame, expectedSender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey, lastAcceptedCounter: 0)
        XCTAssertEqual(decodedPosted, posted)

        let reply = try ProtocolMessage.notificationReply(
            messageCounter: 2,
            notificationId: "0|com.example.chat|42",
            replyText: "On my way!",
            attemptId: "attempt-123"
        )
        let replyFrame = try FrameCodec.encode(message: reply, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)
        let decodedReply = try FrameCodec.decode(frameData: replyFrame, expectedSender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey, lastAcceptedCounter: 0)
        XCTAssertEqual(decodedReply, reply)

        let removed = try ProtocolMessage.notificationRemoved(messageCounter: 3, notificationId: "0|com.example.chat|42")
        let removedFrame = try FrameCodec.encode(message: removed, sender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: removedFrame, expectedSender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey, lastAcceptedCounter: 1),
            removed
        )

        let dismiss = try ProtocolMessage.notificationDismiss(messageCounter: 4, notificationId: "0|com.example.chat|42")
        let dismissFrame = try FrameCodec.encode(message: dismiss, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: dismissFrame, expectedSender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey, lastAcceptedCounter: 2),
            dismiss
        )

        let info = try ProtocolMessage.deviceInfo(messageCounter: 5, deviceName: "POCO F6")
        let infoFrame = try FrameCodec.encode(message: info, sender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: infoFrame, expectedSender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey, lastAcceptedCounter: 3),
            info
        )

        let rich = try ProtocolMessage.notificationPosted(
            messageCounter: 6,
            notificationId: "0|com.example.chat|99",
            appName: "Chat",
            title: "Bob",
            text: "Your verification code is 482910",
            hasReplyAction: true,
            timestamp: 1_700_000_000_000,
            iconBase64: "AAAA",
            avatarBase64: "BBBB",
            pictureBase64: "CCCC",
            actions: [NotificationActionInfo(index: 1, title: "Mark read")],
            smartReplies: ["Thanks!", "On my way"],
            live: NotificationLiveInfo(kind: "progress", progress: 40, max: 100, indeterminate: false, chronometerBase: nil)
        )
        let richFrame = try FrameCodec.encode(message: rich, sender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: richFrame, expectedSender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey, lastAcceptedCounter: 5),
            rich
        )

        let action = try ProtocolMessage.notificationAction(
            messageCounter: 7,
            notificationId: "0|com.example.chat|99",
            actionIndex: 1,
            attemptId: "act-1"
        )
        let actionFrame = try FrameCodec.encode(message: action, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: actionFrame, expectedSender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey, lastAcceptedCounter: 4),
            action
        )

        let active = try ProtocolMessage.notificationActive(messageCounter: 8, ids: ["a", "b"])
        let activeFrame = try FrameCodec.encode(message: active, sender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: activeFrame, expectedSender: ProtocolConstants.senderPhone, key: keys.phoneToMacSymmetricKey, lastAcceptedCounter: 6),
            active
        )

        let hangup = try ProtocolMessage.notificationCallControl(
            messageCounter: 9,
            notificationId: "0|com.whatsapp|7",
            control: "hangup",
            attemptId: "call-1"
        )
        let hangupFrame = try FrameCodec.encode(message: hangup, sender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey)
        XCTAssertEqual(
            try FrameCodec.decode(frameData: hangupFrame, expectedSender: ProtocolConstants.senderMac, key: keys.macToPhoneSymmetricKey, lastAcceptedCounter: 5),
            hangup
        )
        // Protocol strictly forbids answering calls from Mac.
        XCTAssertThrowsError(
            try ProtocolMessage.notificationCallControl(
                messageCounter: 10,
                notificationId: "0|com.whatsapp|7",
                control: "answer",
                attemptId: "call-2"
            )
        )
    }

    func testOneTimeCodeAndMirrorBook() {
        XCTAssertEqual(OneTimeCode.detect(title: "Bank", body: "Your OTP code is 482910"), "482910")
        XCTAssertEqual(OneTimeCode.detect(title: "Google", body: "G-123456 is your verification code"), "123456")
        XCTAssertEqual(OneTimeCode.detect(title: "Login", body: "Use 123-456 to sign in"), "123456")
        XCTAssertEqual(OneTimeCode.detect(title: "Auth", body: "Your code: 847291"), "847291")
        XCTAssertEqual(OneTimeCode.detect(title: "2FA", body: "Use OTP 9944 to verify"), "9944")
        XCTAssertNil(OneTimeCode.detect(title: "Security", body: "Paid $1200 for subscription"))
        XCTAssertNil(OneTimeCode.detect(title: "Confirm", body: "Meeting at 1030 AM"))
        XCTAssertNil(OneTimeCode.detect(title: "Confirm", body: "5:30 PM reminder"))
        XCTAssertNil(OneTimeCode.detect(title: "Order", body: "Order #123456 shipped"))

        let book = NotificationMirrorBook()
        let base = Date(timeIntervalSince1970: 1_000)
        book.recordShown("old", at: base)
        book.recordShown("fresh", at: base.addingTimeInterval(15))
        book.recordRemoval("gone", at: 500)
        XCTAssertTrue(book.isStale("gone", postedAt: 400))
        XCTAssertTrue(book.isStale("gone", postedAt: 500))
        XCTAssertFalse(book.isStale("gone", postedAt: 501))
        book.recordDismissedHere("dismissed", at: base.addingTimeInterval(10))

        let outcome = book.applyActiveSnapshot(
            liveIdentifiers: ["fresh", "dismissed"],
            now: base.addingTimeInterval(20)
        )
        XCTAssertEqual(outcome.remove, ["old"])
        XCTAssertEqual(outcome.redismiss, ["dismissed"])
    }
}
