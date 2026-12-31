import Foundation

public enum ProtocolMessageType: String, Equatable, Sendable {
    case state
    case ack
    case notificationPosted
    case notificationRemoved
    case notificationReply
    case notificationAction
    case notificationCallControl
    case notificationDismiss
    case notificationActive
    case deviceInfo
}

public struct NotificationActionInfo: Equatable, Sendable {
    public let index: Int
    public let title: String

    public init(index: Int, title: String) {
        self.index = index
        self.title = title
    }
}

public struct NotificationLiveInfo: Equatable, Sendable {
    public let kind: String // "progress", "timer", or "call"
    public let progress: Int?
    public let max: Int?
    public let indeterminate: Bool?
    public let chronometerBase: Int64?

    public init(
        kind: String,
        progress: Int? = nil,
        max: Int? = nil,
        indeterminate: Bool? = nil,
        chronometerBase: Int64? = nil
    ) {
        self.kind = kind
        self.progress = progress
        self.max = max
        self.indeterminate = indeterminate
        self.chronometerBase = chronometerBase
    }
}

public struct ProtocolMessage: Equatable, Sendable {
    public static let maxActions = 3
    public static let maxSmartReplies = 3
    public static let maxActiveIds = 200
    public static let maxMediaBase64Length = 32_768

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

    // Rich notification fields (optional, adapted from vmd1/gossip, Apache-2.0).
    public let timestamp: Int64?
    public let iconBase64: String?
    public let avatarBase64: String?
    public let pictureBase64: String?
    public let actions: [NotificationActionInfo]?
    public let smartReplies: [String]?
    public let live: NotificationLiveInfo?
    public let actionIndex: Int?
    public let activeIds: [String]?
    public let callControl: String? // "hangup" or "silence" (never answer)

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
        self.timestamp = nil
        self.iconBase64 = nil
        self.avatarBase64 = nil
        self.pictureBase64 = nil
        self.actions = nil
        self.smartReplies = nil
        self.live = nil
        self.actionIndex = nil
        self.activeIds = nil
        self.callControl = nil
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
        return ProtocolMessage(rawType: .deviceInfo, messageCounter: messageCounter, deviceName: safeName)
    }

    public static func notificationPosted(
        messageCounter: Int64,
        notificationId: String,
        appName: String,
        title: String,
        text: String,
        hasReplyAction: Bool,
        timestamp: Int64? = nil,
        iconBase64: String? = nil,
        avatarBase64: String? = nil,
        pictureBase64: String? = nil,
        actions: [NotificationActionInfo]? = nil,
        smartReplies: [String]? = nil,
        live: NotificationLiveInfo? = nil
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        if let actions, actions.count > maxActions {
            throw ProtocolError.invalidJsonPayload
        }
        if let smartReplies, smartReplies.count > maxSmartReplies {
            throw ProtocolError.invalidJsonPayload
        }
        if let live, !["progress", "timer", "call"].contains(live.kind) {
            throw ProtocolError.invalidJsonPayload
        }
        if let iconBase64, iconBase64.count > maxMediaBase64Length {
            throw ProtocolError.invalidJsonPayload
        }
        if let avatarBase64, avatarBase64.count > maxMediaBase64Length {
            throw ProtocolError.invalidJsonPayload
        }
        if let pictureBase64, pictureBase64.count > maxMediaBase64Length {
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
            timestamp: timestamp,
            iconBase64: iconBase64,
            avatarBase64: avatarBase64,
            pictureBase64: pictureBase64,
            actions: actions,
            smartReplies: smartReplies,
            live: live
        )
    }

    public static func notificationRemoved(
        messageCounter: Int64,
        notificationId: String,
        timestamp: Int64? = nil
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationRemoved,
            messageCounter: messageCounter,
            notificationId: notificationId,
            timestamp: timestamp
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
            replyText: replyText,
            attemptId: attemptId
        )
    }

    public static func notificationAction(
        messageCounter: Int64,
        notificationId: String,
        actionIndex: Int,
        attemptId: String
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, !notificationId.isEmpty, actionIndex >= 0, !attemptId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationAction,
            messageCounter: messageCounter,
            notificationId: notificationId,
            attemptId: attemptId,
            actionIndex: actionIndex
        )
    }

    public static func notificationCallControl(
        messageCounter: Int64,
        notificationId: String,
        control: String,
        attemptId: String
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1,
              !notificationId.isEmpty,
              (control == "hangup" || control == "silence"),
              !attemptId.isEmpty else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationCallControl,
            messageCounter: messageCounter,
            notificationId: notificationId,
            attemptId: attemptId,
            callControl: control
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
            notificationId: notificationId
        )
    }

    public static func notificationActive(
        messageCounter: Int64,
        ids: [String]
    ) throws -> ProtocolMessage {
        guard messageCounter >= 1, ids.count <= maxActiveIds else {
            throw ProtocolError.invalidJsonPayload
        }
        return ProtocolMessage(
            rawType: .notificationActive,
            messageCounter: messageCounter,
            activeIds: ids
        )
    }

    private init(
        rawType: ProtocolMessageType,
        messageCounter: Int64,
        notificationId: String? = nil,
        appName: String? = nil,
        title: String? = nil,
        text: String? = nil,
        hasReplyAction: Bool? = nil,
        replyText: String? = nil,
        attemptId: String? = nil,
        deviceName: String? = nil,
        timestamp: Int64? = nil,
        iconBase64: String? = nil,
        avatarBase64: String? = nil,
        pictureBase64: String? = nil,
        actions: [NotificationActionInfo]? = nil,
        smartReplies: [String]? = nil,
        live: NotificationLiveInfo? = nil,
        actionIndex: Int? = nil,
        activeIds: [String]? = nil,
        callControl: String? = nil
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
        self.timestamp = timestamp
        self.iconBase64 = iconBase64
        self.avatarBase64 = avatarBase64
        self.pictureBase64 = pictureBase64
        self.actions = actions
        self.smartReplies = smartReplies
        self.live = live
        self.actionIndex = actionIndex
        self.activeIds = activeIds
        self.callControl = callControl
    }

    /// Canonical compact JSON encoding. For state/ack, matches docs/protocol.md exactly.
    public func encodeJson() -> Data {
        switch type {
        case .state, .ack:
            let boolText = isDndOn ? "true" : "false"
            let json = "{\"type\":\"\(type.rawValue)\",\"isDndOn\":\(boolText),\"stateVersion\":\(stateVersion),\"messageCounter\":\(messageCounter)}"
            return Data(json.utf8)

        case .notificationPosted:
            var dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? "",
                "appName": appName ?? "",
                "title": title ?? "",
                "text": text ?? "",
                "hasReplyAction": hasReplyAction ?? false
            ]
            if let timestamp { dict["timestamp"] = timestamp }
            if let iconBase64 { dict["iconBase64"] = iconBase64 }
            if let avatarBase64 { dict["avatarBase64"] = avatarBase64 }
            if let pictureBase64 { dict["pictureBase64"] = pictureBase64 }
            if let actions, !actions.isEmpty {
                dict["actions"] = actions.map { ["index": $0.index, "title": $0.title] }
            }
            if let smartReplies, !smartReplies.isEmpty {
                dict["smartReplies"] = smartReplies
            }
            if let live {
                var liveDict: [String: Any] = ["kind": live.kind]
                if let progress = live.progress { liveDict["progress"] = progress }
                if let max = live.max { liveDict["max"] = max }
                if let indeterminate = live.indeterminate { liveDict["indeterminate"] = indeterminate }
                if let chronometerBase = live.chronometerBase { liveDict["chronometerBase"] = chronometerBase }
                dict["live"] = liveDict
            }
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()

        case .notificationRemoved:
            var dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? ""
            ]
            if let timestamp { dict["timestamp"] = timestamp }
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()

        case .notificationCallControl:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? "",
                "control": callControl ?? "",
                "attemptId": attemptId ?? ""
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()

        case .notificationDismiss:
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

        case .notificationAction:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "notificationId": notificationId ?? "",
                "actionIndex": actionIndex ?? 0,
                "attemptId": attemptId ?? ""
            ]
            return (try? JSONSerialization.data(withJSONObject: dict, options: [])) ?? Data()

        case .notificationActive:
            let dict: [String: Any] = [
                "type": type.rawValue,
                "messageCounter": messageCounter,
                "ids": activeIds ?? []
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
            let allowedKeys: Set<String> = [
                "type", "messageCounter", "notificationId", "appName", "title", "text", "hasReplyAction",
                "timestamp", "iconBase64", "avatarBase64", "pictureBase64", "actions", "smartReplies", "live"
            ]
            guard Set(dictionary.keys).isSubset(of: allowedKeys),
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String,
                  let appName = dictionary["appName"] as? String,
                  let title = dictionary["title"] as? String,
                  let text = dictionary["text"] as? String,
                  let hasReplyAction = strictBoolean(dictionary["hasReplyAction"]) else {
                throw ProtocolError.invalidJsonPayload
            }

            let timestamp = try optionalInt64(dictionary, key: "timestamp")
            let iconBase64 = try optionalString(dictionary, key: "iconBase64")
            let avatarBase64 = try optionalString(dictionary, key: "avatarBase64")
            let pictureBase64 = try optionalString(dictionary, key: "pictureBase64")
            let actions = try parseActions(dictionary["actions"])
            let smartReplies = try parseStringArray(dictionary["smartReplies"], maxCount: maxSmartReplies)
            let live = try parseLiveInfo(dictionary["live"])

            return try .notificationPosted(
                messageCounter: messageCounter,
                notificationId: notificationId,
                appName: appName,
                title: title,
                text: text,
                hasReplyAction: hasReplyAction,
                timestamp: timestamp,
                iconBase64: iconBase64,
                avatarBase64: avatarBase64,
                pictureBase64: pictureBase64,
                actions: actions,
                smartReplies: smartReplies,
                live: live
            )

        case .notificationRemoved:
            let allowedKeys: Set<String> = ["type", "messageCounter", "notificationId", "timestamp"]
            guard Set(dictionary.keys).isSubset(of: allowedKeys),
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            let timestamp = try optionalInt64(dictionary, key: "timestamp")
            return try .notificationRemoved(
                messageCounter: messageCounter,
                notificationId: notificationId,
                timestamp: timestamp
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

        case .notificationAction:
            guard dictionary.count == 5,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String,
                  let actionIndex = strictInt64(dictionary["actionIndex"]),
                  actionIndex >= 0,
                  actionIndex <= Int64(Int.max),
                  let attemptId = dictionary["attemptId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationAction(
                messageCounter: messageCounter,
                notificationId: notificationId,
                actionIndex: Int(actionIndex),
                attemptId: attemptId
            )

        case .notificationCallControl:
            guard dictionary.count == 5,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let notificationId = dictionary["notificationId"] as? String,
                  let control = dictionary["control"] as? String,
                  let attemptId = dictionary["attemptId"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationCallControl(
                messageCounter: messageCounter,
                notificationId: notificationId,
                control: control,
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

        case .notificationActive:
            guard dictionary.count == 3,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let ids = try parseStringArray(dictionary["ids"], maxCount: maxActiveIds) else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .notificationActive(messageCounter: messageCounter, ids: ids)

        case .deviceInfo:
            guard dictionary.count == 3,
                  let messageCounter = strictInt64(dictionary["messageCounter"]),
                  let deviceName = dictionary["deviceName"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            return try .deviceInfo(messageCounter: messageCounter, deviceName: deviceName)
        }
    }

    private static func optionalString(_ dict: [String: Any], key: String) throws -> String? {
        guard let raw = dict[key] else { return nil }
        guard let string = raw as? String else { throw ProtocolError.invalidJsonPayload }
        return string
    }

    private static func optionalInt64(_ dict: [String: Any], key: String) throws -> Int64? {
        guard let raw = dict[key] else { return nil }
        guard let value = strictInt64(raw) else { throw ProtocolError.invalidJsonPayload }
        return value
    }

    private static func parseStringArray(_ raw: Any?, maxCount: Int) throws -> [String]? {
        guard let raw else { return nil }
        guard let items = raw as? [Any], items.count <= maxCount else {
            throw ProtocolError.invalidJsonPayload
        }
        var strings: [String] = []
        strings.reserveCapacity(items.count)
        for item in items {
            guard let s = item as? String else { throw ProtocolError.invalidJsonPayload }
            strings.append(s)
        }
        return strings
    }

    private static func parseActions(_ raw: Any?) throws -> [NotificationActionInfo]? {
        guard let raw else { return nil }
        guard let items = raw as? [Any], items.count <= maxActions else {
            throw ProtocolError.invalidJsonPayload
        }
        var parsed: [NotificationActionInfo] = []
        parsed.reserveCapacity(items.count)
        for item in items {
            guard let obj = item as? [String: Any],
                  obj.count == 2,
                  let index = strictInt64(obj["index"]),
                  index >= 0,
                  index <= Int64(Int.max),
                  let title = obj["title"] as? String else {
                throw ProtocolError.invalidJsonPayload
            }
            parsed.append(NotificationActionInfo(index: Int(index), title: title))
        }
        return parsed
    }

    private static func parseLiveInfo(_ raw: Any?) throws -> NotificationLiveInfo? {
        guard let raw else { return nil }
        guard let obj = raw as? [String: Any] else {
            throw ProtocolError.invalidJsonPayload
        }
        let allowed: Set<String> = ["kind", "progress", "max", "indeterminate", "chronometerBase"]
        guard Set(obj.keys).isSubset(of: allowed),
              let kind = obj["kind"] as? String,
              ["progress", "timer", "call"].contains(kind) else {
            throw ProtocolError.invalidJsonPayload
        }
        let progress = try optionalInt64(obj, key: "progress").map { Int(clamping: $0) }
        let maxValue = try optionalInt64(obj, key: "max").map { Int(clamping: $0) }
        var indeterminate: Bool?
        if let rawInd = obj["indeterminate"] {
            guard let boolVal = strictBoolean(rawInd) else { throw ProtocolError.invalidJsonPayload }
            indeterminate = boolVal
        }
        let chronometerBase = try optionalInt64(obj, key: "chronometerBase")
        return NotificationLiveInfo(
            kind: kind,
            progress: progress,
            max: maxValue,
            indeterminate: indeterminate,
            chronometerBase: chronometerBase
        )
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
