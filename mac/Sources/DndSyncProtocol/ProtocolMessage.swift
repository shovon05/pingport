import Foundation

public enum ProtocolMessageType: String, Equatable, Sendable {
    case state
    case ack
}

public struct ProtocolMessage: Equatable, Sendable {
    public let type: ProtocolMessageType
    public let isDndOn: Bool
    public let stateVersion: Int64
    public let messageCounter: Int64

    public init(
        type: ProtocolMessageType,
        isDndOn: Bool,
        stateVersion: Int64,
        messageCounter: Int64
    ) throws {
        guard stateVersion >= 0, messageCounter >= 1 else {
            throw ProtocolError.invalidJsonPayload
        }
        self.type = type
        self.isDndOn = isDndOn
        self.stateVersion = stateVersion
        self.messageCounter = messageCounter
    }

    /// Canonical compact JSON encoding with fixed key order matching docs/protocol.md.
    public func encodeJson() -> Data {
        let boolText = isDndOn ? "true" : "false"
        let json = "{\"type\":\"\(type.rawValue)\",\"isDndOn\":\(boolText),\"stateVersion\":\(stateVersion),\"messageCounter\":\(messageCounter)}"
        return Data(json.utf8)
    }

    /// Strictly parses the four required fields and rejects unknown keys or coerced types.
    public static func decodeJson(_ data: Data) throws -> ProtocolMessage {
        guard let parsedObject = try? JSONSerialization.jsonObject(with: data, options: []),
              let dictionary = parsedObject as? [String: Any],
              dictionary.count == 4 else {
            throw ProtocolError.invalidJsonPayload
        }

        guard let typeString = dictionary["type"] as? String,
              let messageType = ProtocolMessageType(rawValue: typeString) else {
            throw ProtocolError.invalidJsonPayload
        }

        guard let isDndOn = strictBoolean(dictionary["isDndOn"]),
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
        // Reject floating-point JSON numbers such as 1.0 or 1.5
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
