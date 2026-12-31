import Foundation

public enum ProtocolMessageType: String, Equatable, Sendable {
    case state
    case ack
    case notificationPosted
    case notificationRemoved
    case notificationReply
    case notificationDismiss
    case deviceInfo
}

public struct ProtocolMessage: Equatable, Sendable {
    public let type: ProtocolMessageType
    public let isDndOn: Bool
    public let stateVersion: Int64
    public let messageCounter: Int64

    // Notification mirroring fields (present only on notification* types).
    public let notificationId: String?
    public let appName: String?
    public let title: String?
    public let text: String?
    public let hasReplyAction: Bool?
    public let replyText: String?
    public let attemptId: String?
    public let deviceName: String?

    public init(
        type: ProtocolMessageType,
        isDndOn: Bool,
        stateVersion: Int64,
        messageCounter: Int64
    ) throws {
        guard (type == .state || type == .ack), stateVersion >= 0, messageCounter >= 1 else {
            throw ProtocolError.invalidJsonPayload
        }
        self.type = type
        self.isDndOn = isDndOn
        self.stateVersion = stateVersion
        self.messageCounter = messageCounter
        self.notificationId = nil
        self.appName = nil
        self.title = nil
        self.text = nil
        self.hasReplyAction = nil
        self.replyText = nil
        self.attemptId = nil
        self.deviceName = nil
    }

    public static func deviceInfo(
        messageCounter: Int64,
        deviceName: String
    ) throws -> ProtocolMessage {
        let trimmed = deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard messageCounter >= 1, !trimmed.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        let safeName = String(trimmed.replacingOccurrences(of: "\0", with: "").prefix(64))
        return ProtocolMessage(
            rawType: .deviceInfo,
            messageCounter: messageCounter,
            notificationId: nil,
            appName: nil,
            title: nil,
            text: nil,
            hasReplyAction: nil,
            replyText: nil,
            attemptId: nil,
            deviceName: safeName
        )
    }

    public static func notificationPosted(
        messageCounter: Int64,
        notificationId: String,
        appName: String,
        title: String,
        text: String,
        hasReplyAction: Bool
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationPosted,
            messageCounter: messageCounter,
            notificationId: notificationId,
            appName: appName,
            title: title,
            text: text,
            hasReplyAction: hasReplyAction,
            replyText: nil,
            attemptId: nil
        )
    }

    public static func notificationRemoved(
        messageCounter: Int64,
        notificationId: String
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationRemoved,
            messageCounter: messageCounter,
            notificationId: notificationId,
            appName: nil,
            title: nil,
            text: nil,
            hasReplyAction: nil,
            replyText: nil,
            attemptId: nil
        )
    }

    public static func notificationReply(
        messageCounter: Int64,
        notificationId: String,
        replyText: String,
        attemptId: String
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty, !replyText.isEmpty, !attemptId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationReply,
            messageCounter: messageCounter,
            notificationId: notificationId,
            appName: nil,
            title: nil,
            text: nil,
            hasReplyAction: nil,
            replyText: replyText,
            attemptId: attemptId
        )
    }

    public static func notificationDismiss(
        messageCounter: Int64,
        notificationId: String
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationDismiss,
            messageCounter: messageCounter,
            notificationId: notificationId,
            appName: nil,
            title: nil,
            text: nil,
            hasReplyAction: nil,
            replyText: nil,
            attemptId: nil
        )
    }

    private init(
        rawType: ProtocolMessageType,
        messageCounter: Int64,
        notificationId: String?,
        appName: String?,
        title: String?,
        text: String?,
        hasReplyAction: Bool?,
        replyText: String?,
        attemptId: String?,
        deviceName: String? = nil
    ) {
        self.type = rawType
        self.isDndOn = false
        self.stateVersion = 0
        self.messageCounter = messageCounter
        self.notificationId = notificationId
        self.appName = appName
        self.title = title
        self.text = text
        self.hasReplyAction = hasReplyAction
        self.replyText = replyText
        self.attemptId = attemptId
        self.deviceName = deviceName
    }

    /// Canonical compact JSON encoding. For state/ack, matches docs/protocol.md exactly.
    public func encodeJson() -> Data {
        switch type {
        case .state, .ack:
            let boolText = isDndOn ? "true" : "false"
            let json = "{\"type\":\"\(type.rawValue)\",\"isDndOn\":\(boolText),\"stateVersion\":\(stateVersion),\"messageCounter\":\(messageCounter)}"
            return Data(json.utf8)
        case .notificationPosted:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? "",
                "appName": appName ?? "",
                "title": title ?? "",
                "text": text ?? "",
                "hasReplyAction": hasReplyAction ?? false
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()
        case .notificationRemoved, .notificationDismiss:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? ""
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()
        case .notificationReply:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? "",
                "replyText": replyText ?? "",
                "attemptId": attemptId ?? ""
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()
        case .deviceInfo:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "deviceName": deviceName ?? ""
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()
        }
    }

    /// Strictly parses each supported message type and rejects unknown keys or coerced types.
    public static func decodeJson(_ data: Data) throws -> ProtocolMessage {
        guard let parsedObject = try? JSONSerialization.jsonObject(with: data, options: []),
              let dictionary = parsedObject as? [String: Any],
              let typeString = dictionary["type"] as? String,
              let messageType = ProtocolMessageType(rawValue: typeString) else {
            throw ProtocolError.invalidJsonPayload
        }

        switch messageType {
        case .state, .ack:
            guard dictionary.count == 4,
                  let isDndOn = strictBoolean(dictionary["isDndOn"]),
                  let stateVersion = strictInt64(dictionary["stateVersion"]),
                  let messageCounter = strictInt64(dictionary["messageCounter"]) else {
                throw ProtocolError.invalidJsonPayload
            }
            return try ProtocolMessage(
                type: messageType,
                isDndOn: isDndOn,
                stateVersion: stateVersion,
                messageCounter: messageCounter
            )

        case .notificationPosted:
            guard dictionary.count == 7,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String,
                  let appName = dictionary["appName"] as? String,
                  let title = dictionary["title"] as? String,
                  let text = dictionary["text"] as? String,
                  let hasReplyAction = strictBoolean(dictionary["hasReplyAction"]) else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationPosted(
                messageCounter: messageCounter,
                notificationId: notificationId,
                appName: appName,
                title: title,
                text: text,
                hasReplyAction: hasReplyAction
            )

        case .notificationRemoved:
            guard dictionary.count == 3,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationRemoved(
                messageCounter: messageCounter,
                notificationId: notificationId
            )

        case .notificationReply:
            guard dictionary.count == 5,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String,
                  let replyText = dictionary["replyText"] as? String,
                  let attemptId = dictionary["attemptId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationReply(
                messageCounter: messageCounter,
                notificationId: notificationId,
                replyText: replyText,
                attemptId: attemptId
            )

        case .notificationDismiss:
            guard dictionary.count == 3,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationDismiss(
                messageCounter: messageCounter,
                notificationId: notificationId
            )

        case .deviceInfo:
            guard dictionary.count == 3,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let deviceName = dictionary["deviceName"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .deviceInfo(
                messageCounter: messageCounter,
                deviceName: deviceName
            )
        }
    }

    private static func strictBoolean(_ rawValue: Any?) -> Bool? {
        guard let number = rawValue as? NSNumber else {
            return nil
        }
        guard CFGetTypeID(number) == CFBooleanGetTypeID() else {
            return nil
        }
        return number.boolValue
    }

    private static func strictInt64(_ rawValue: Any?) -> Int64? {
        guard let number = rawValue as? NSNumber else {
            return nil
        }
        guard CFGetTypeID(number) != CFBooleanGetTypeID() else {
            return nil
        }
        let objCType = String(cString: number.objCType)
        if objCType == "d" || objCType == "f" {
            return nil
        }
        let doubleValue = number.doubleValue
        if !doubleValue.isFinite {
            return nil
        }
        let intValue = number.int64Value
        if Double(intValue) != doubleValue {
            return nil
        }
        return intValue
    }
}
