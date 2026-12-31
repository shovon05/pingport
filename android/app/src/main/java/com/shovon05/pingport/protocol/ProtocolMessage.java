package com.shovon05.pingport.protocol;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Plaintext JSON message with strict zero-dependency encoding and parsing.
 * Supports DND state/ack (exact 4-field format) and Android -> Mac notification mirroring.
 */
public final class ProtocolMessage {
    public enum MessageType {
        STATE("state"),
        ACK("ack"),
        NOTIFICATION_POSTED("notificationPosted"),
        NOTIFICATION_REMOVED("notificationRemoved"),
        NOTIFICATION_REPLY("notificationReply"),
        NOTIFICATION_DISMISS("notificationDismiss"),
        DEVICE_INFO("deviceInfo");

        private final String wireValue;

        MessageType(String wireValue) {
            this.wireValue = wireValue;
        }

        public String getWireValue() {
            return wireValue;
        }

        public static MessageType fromWireValue(String value) throws ProtocolException {
            for (MessageType candidate : values()) {
                if (candidate.wireValue.equals(value)) {
                    return candidate;
                }
            }
            throw new ProtocolException("Unsupported message type: " + value);
        }
    }

    private final MessageType type;
    private final boolean isDndOn;
    private final long stateVersion;
    private final long messageCounter;

    private final String notificationId;
    private final String appName;
    private final String title;
    private final String text;
    private final Boolean hasReplyAction;
    private final String replyText;
    private final String attemptId;
    private final String deviceName;

    public ProtocolMessage(MessageType type, boolean isDndOn, long stateVersion, long messageCounter)
            throws ProtocolException {
        if ((type != MessageType.STATE && type != MessageType.ACK)
                || stateVersion < 0
                || messageCounter < 1) {
            throw new ProtocolException("Invalid message field values");
        }
        this.type = type;
        this.isDndOn = isDndOn;
        this.stateVersion = stateVersion;
        this.messageCounter = messageCounter;
        this.notificationId = null;
        this.appName = null;
        this.title = null;
        this.text = null;
        this.hasReplyAction = null;
        this.replyText = null;
        this.attemptId = null;
        this.deviceName = null;
    }

    private ProtocolMessage(
            MessageType type,
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            Boolean hasReplyAction,
            String replyText,
            String attemptId,
            String deviceName) {
        this.type = type;
        this.isDndOn = false;
        this.stateVersion = 0L;
        this.messageCounter = messageCounter;
        this.notificationId = notificationId;
        this.appName = appName;
        this.title = title;
        this.text = text;
        this.hasReplyAction = hasReplyAction;
        this.replyText = replyText;
        this.attemptId = attemptId;
        this.deviceName = deviceName;
    }

    public static ProtocolMessage deviceInfo(long messageCounter, String deviceName)
            throws ProtocolException {
        String trimmed = deviceName == null ? "" : deviceName.trim();
        if (messageCounter < 1 || trimmed.isEmpty()) {
            throw new ProtocolException("Invalid deviceInfo fields");
        }
        String safe = trimmed.replace("\0", "");
        if (safe.length() > 64) {
            safe = safe.substring(0, 64);
        }
        return new ProtocolMessage(
                MessageType.DEVICE_INFO, messageCounter, null, null, null, null, null, null, null, safe);
    }

    public static ProtocolMessage notificationPosted(
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            boolean hasReplyAction) throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationPosted fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_POSTED,
                messageCounter,
                notificationId,
                appName == null ? "" : appName,
                title == null ? "" : title,
                text == null ? "" : text,
                hasReplyAction,
                null,
                null,
                null);
    }

    public static ProtocolMessage notificationRemoved(long messageCounter, String notificationId)
            throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationRemoved fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_REMOVED,
                messageCounter,
                notificationId,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    public static ProtocolMessage notificationReply(
            long messageCounter, String notificationId, String replyText, String attemptId)
            throws ProtocolException {
        if (messageCounter < 1
                || notificationId == null || notificationId.isEmpty()
                || replyText == null || replyText.isEmpty()
                || attemptId == null || attemptId.isEmpty()) {
            throw new ProtocolException("Invalid notificationReply fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_REPLY,
                messageCounter,
                notificationId,
                null,
                null,
                null,
                null,
                replyText,
                attemptId,
                null);
    }

    public static ProtocolMessage notificationDismiss(long messageCounter, String notificationId)
            throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationDismiss fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_DISMISS,
                messageCounter,
                notificationId,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    public MessageType getType() { return type; }
    public boolean isDndOn() { return isDndOn; }
    public long getStateVersion() { return stateVersion; }
    public long getMessageCounter() { return messageCounter; }
    public String getNotificationId() { return notificationId; }
    public String getAppName() { return appName; }
    public String getTitle() { return title; }
    public String getText() { return text; }
    public Boolean getHasReplyAction() { return hasReplyAction; }
    public String getReplyText() { return replyText; }
    public String getAttemptId() { return attemptId; }
    public String getDeviceName() { return deviceName; }

    public byte[] encodeJson() {
        String json;
        switch (type) {
            case STATE:
            case ACK:
                json = "{\"type\":\"" + type.getWireValue()
                        + "\",\"isDndOn\":" + (isDndOn ? "true" : "false")
                        + ",\"stateVersion\":" + stateVersion
                        + ",\"messageCounter\":" + messageCounter + "}";
                break;
            case NOTIFICATION_POSTED:
                json = "{\"type\":\"" + type.getWireValue()
                        + "\",\"messageCounter\":" + messageCounter
                        + ",\"notificationId\":" + quoteJson(notificationId)
                        + ",\"appName\":" + quoteJson(appName)
                        + ",\"title\":" + quoteJson(title)
                        + ",\"text\":" + quoteJson(text)
                        + ",\"hasReplyAction\":" + (Boolean.TRUE.equals(hasReplyAction) ? "true" : "false") + "}";
                break;
            case NOTIFICATION_REMOVED:
            case NOTIFICATION_DISMISS:
                json = "{\"type\":\"" + type.getWireValue()
                        + "\",\"messageCounter\":" + messageCounter
                        + ",\"notificationId\":" + quoteJson(notificationId) + "}";
                break;
            case NOTIFICATION_REPLY:
                json = "{\"type\":\"" + type.getWireValue()
                        + "\",\"messageCounter\":" + messageCounter
                        + ",\"notificationId\":" + quoteJson(notificationId)
                        + ",\"replyText\":" + quoteJson(replyText)
                        + ",\"attemptId\":" + quoteJson(attemptId) + "}";
                break;
            case DEVICE_INFO:
                json = "{\"type\":\"" + type.getWireValue()
                        + "\",\"messageCounter\":" + messageCounter
                        + ",\"deviceName\":" + quoteJson(deviceName) + "}";
                break;
            default:
                throw new IllegalStateException("Unhandled type: " + type);
        }
        return json.getBytes(StandardCharsets.UTF_8);
    }

    public static ProtocolMessage decodeJson(byte[] utf8Bytes) throws ProtocolException {
        if (utf8Bytes == null || utf8Bytes.length == 0) {
            throw new ProtocolException("Empty JSON payload");
        }
        String text = new String(utf8Bytes, StandardCharsets.UTF_8);
        Map<String, Object> fields = new StrictFlatJsonParser(text).parseObject();
        Object rawType = fields.get("type");
        if (!(rawType instanceof String)) {
            throw new ProtocolException("Missing or invalid message type");
        }
        MessageType type = MessageType.fromWireValue((String) rawType);

        switch (type) {
            case STATE:
            case ACK: {
                if (fields.size() != 4) {
                    throw new ProtocolException("Expected exactly 4 JSON fields");
                }
                Object rawIsDndOn = fields.get("isDndOn");
                Object rawStateVersion = fields.get("stateVersion");
                Object rawMessageCounter = fields.get("messageCounter");
                if (!(rawIsDndOn instanceof Boolean)
                        || !(rawStateVersion instanceof Long)
                        || !(rawMessageCounter instanceof Long)) {
                    throw new ProtocolException("Invalid JSON field types");
                }
                return new ProtocolMessage(type, (Boolean) rawIsDndOn, (Long) rawStateVersion, (Long) rawMessageCounter);
            }
            case NOTIFICATION_POSTED: {
                if (fields.size() != 7) {
                    throw new ProtocolException("Expected exactly 7 JSON fields for notificationPosted");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object appName = fields.get("appName");
                Object title = fields.get("title");
                Object body = fields.get("text");
                Object hasReply = fields.get("hasReplyAction");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(appName instanceof String)
                        || !(title instanceof String)
                        || !(body instanceof String)
                        || !(hasReply instanceof Boolean)) {
                    throw new ProtocolException("Invalid notificationPosted field types");
                }
                return notificationPosted(
                        (Long) counter, (String) id, (String) appName, (String) title, (String) body, (Boolean) hasReply);
            }
            case NOTIFICATION_REMOVED: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for notificationRemoved");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                if (!(counter instanceof Long) || !(id instanceof String)) {
                    throw new ProtocolException("Invalid notificationRemoved field types");
                }
                return notificationRemoved((Long) counter, (String) id);
            }
            case NOTIFICATION_REPLY: {
                if (fields.size() != 5) {
                    throw new ProtocolException("Expected exactly 5 JSON fields for notificationReply");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object replyText = fields.get("replyText");
                Object attemptId = fields.get("attemptId");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(replyText instanceof String)
                        || !(attemptId instanceof String)) {
                    throw new ProtocolException("Invalid notificationReply field types");
                }
                return notificationReply((Long) counter, (String) id, (String) replyText, (String) attemptId);
            }
            case NOTIFICATION_DISMISS: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for notificationDismiss");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                if (!(counter instanceof Long) || !(id instanceof String)) {
                    throw new ProtocolException("Invalid notificationDismiss field types");
                }
                return notificationDismiss((Long) counter, (String) id);
            }
            case DEVICE_INFO: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for deviceInfo");
                }
                Object counter = fields.get("messageCounter");
                Object name = fields.get("deviceName");
                if (!(counter instanceof Long) || !(name instanceof String)) {
                    throw new ProtocolException("Invalid deviceInfo field types");
                }
                return deviceInfo((Long) counter, (String) name);
            }
            default:
                throw new ProtocolException("Unsupported message type");
        }
    }

    private static String quoteJson(String value) {
        String safe = value == null ? "" : value;
        StringBuilder builder = new StringBuilder(safe.length() + 2);
        builder.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char character = safe.charAt(i);
            switch (character) {
                case '"': builder.append("\\\""); break;
                case '\\': builder.append("\\\\"); break;
                case '\b': builder.append("\\b"); break;
                case '\f': builder.append("\\f"); break;
                case '\n': builder.append("\\n"); break;
                case '\r': builder.append("\\r"); break;
                case '\t': builder.append("\\t"); break;
                default:
                    if (character < 0x20) {
                        builder.append(String.format("\\u%04x", (int) character));
                    } else {
                        builder.append(character);
                    }
            }
        }
        builder.append('"');
        return builder.toString();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ProtocolMessage)) return false;
        ProtocolMessage that = (ProtocolMessage) other;
        return isDndOn == that.isDndOn
                && stateVersion == that.stateVersion
                && messageCounter == that.messageCounter
                && type == that.type
                && Objects.equals(notificationId, that.notificationId)
                && Objects.equals(appName, that.appName)
                && Objects.equals(title, that.title)
                && Objects.equals(text, that.text)
                && Objects.equals(hasReplyAction, that.hasReplyAction)
                && Objects.equals(replyText, that.replyText)
                && Objects.equals(attemptId, that.attemptId)
                && Objects.equals(deviceName, that.deviceName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                type, isDndOn, stateVersion, messageCounter,
                notificationId, appName, title, text, hasReplyAction, replyText, attemptId, deviceName);
    }

    @Override
    public String toString() {
        return new String(encodeJson(), StandardCharsets.UTF_8);
    }

    private static final class StrictFlatJsonParser {
        private final String input;
        private int position;

        StrictFlatJsonParser(String input) {
            this.input = input;
        }

        Map<String, Object> parseObject() throws ProtocolException {
            Map<String, Object> result = new HashMap<>();
            skipWhitespace();
            expectChar('{');
            skipWhitespace();
            if (peekChar() == '}') {
                position++;
                skipWhitespace();
                ensureEnd();
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                if (result.containsKey(key)) {
                    throw new ProtocolException("Duplicate JSON key: " + key);
                }
                skipWhitespace();
                expectChar(':');
                skipWhitespace();
                Object value = parseValue();
                result.put(key, value);
                skipWhitespace();
                char separator = readChar();
                if (separator == '}') break;
                if (separator != ',') {
                    throw new ProtocolException("Expected ',' or '}' in JSON object");
                }
            }
            skipWhitespace();
            ensureEnd();
            return result;
        }

        private Object parseValue() throws ProtocolException {
            char next = peekChar();
            if (next == '"') return parseString();
            if (next == 't') { expectLiteral("true"); return Boolean.TRUE; }
            if (next == 'f') { expectLiteral("false"); return Boolean.FALSE; }
            if (next == '-' || (next >= '0' && next <= '9')) return parseStrictLong();
            throw new ProtocolException("Unsupported JSON value token");
        }

        private String parseString() throws ProtocolException {
            expectChar('"');
            StringBuilder builder = new StringBuilder();
            while (position < input.length()) {
                char character = input.charAt(position++);
                if (character == '"') return builder.toString();
                if (character == '\\') {
                    if (position >= input.length()) {
                        throw new ProtocolException("Unterminated escape sequence");
                    }
                    char escaped = input.charAt(position++);
                    switch (escaped) {
                        case '"': builder.append('"'); break;
                        case '\\': builder.append('\\'); break;
                        case '/': builder.append('/'); break;
                        case 'b': builder.append('\b'); break;
                        case 'f': builder.append('\f'); break;
                        case 'n': builder.append('\n'); break;
                        case 'r': builder.append('\r'); break;
                        case 't': builder.append('\t'); break;
                        case 'u':
                            if (position + 4 > input.length()) {
                                throw new ProtocolException("Truncated unicode escape");
                            }
                            String hex = input.substring(position, position + 4);
                            try {
                                builder.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException exception) {
                                throw new ProtocolException("Invalid unicode escape", exception);
                            }
                            position += 4;
                            break;
                        default:
                            throw new ProtocolException("Invalid escape character");
                    }
                } else if (character < 0x20) {
                    throw new ProtocolException("Unescaped control character in JSON string");
                } else {
                    builder.append(character);
                }
            }
            throw new ProtocolException("Unterminated JSON string");
        }

        private Long parseStrictLong() throws ProtocolException {
            int start = position;
            if (peekChar() == '-') position++;
            if (position >= input.length() || !isDigit(input.charAt(position))) {
                throw new ProtocolException("Invalid JSON integer");
            }
            if (input.charAt(position) == '0') {
                position++;
                if (position < input.length() && isDigit(input.charAt(position))) {
                    throw new ProtocolException("Leading zero not allowed in JSON integer");
                }
            } else {
                while (position < input.length() && isDigit(input.charAt(position))) position++;
            }
            if (position < input.length()) {
                char trailing = input.charAt(position);
                if (trailing == '.' || trailing == 'e' || trailing == 'E') {
                    throw new ProtocolException("Floating-point numbers are not allowed");
                }
            }
            try {
                return Long.parseLong(input.substring(start, position));
            } catch (NumberFormatException exception) {
                throw new ProtocolException("JSON integer out of range", exception);
            }
        }

        private void expectLiteral(String literal) throws ProtocolException {
            if (!input.startsWith(literal, position)) {
                throw new ProtocolException("Expected literal " + literal);
            }
            position += literal.length();
        }

        private void expectChar(char expected) throws ProtocolException {
            char actual = readChar();
            if (actual != expected) {
                throw new ProtocolException("Expected '" + expected + "'");
            }
        }

        private char readChar() throws ProtocolException {
            if (position >= input.length()) throw new ProtocolException("Unexpected end of JSON input");
            return input.charAt(position++);
        }

        private char peekChar() throws ProtocolException {
            if (position >= input.length()) throw new ProtocolException("Unexpected end of JSON input");
            return input.charAt(position);
        }

        private void skipWhitespace() {
            while (position < input.length()) {
                char c = input.charAt(position);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') position++;
                else break;
            }
        }

        private void ensureEnd() throws ProtocolException {
            if (position != input.length()) throw new ProtocolException("Trailing characters after JSON object");
        }

        private boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
