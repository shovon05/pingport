package com.android.dndsync.protocol;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Plaintext JSON message with strict zero-dependency encoding and parsing.
 * Format: {"type":"state|ack","isDndOn":bool,"stateVersion":long,"messageCounter":long}
 */
public final class ProtocolMessage {
    public enum MessageType {
        STATE("state"),
        ACK("ack");

        private final String wireValue;

        MessageType(String wireValue) {
            this.wireValue = wireValue;
        }

        public String getWireValue() {
            return wireValue;
        }

        public static MessageType fromWireValue(String value) throws ProtocolException {
            if ("state".equals(value)) {
                return STATE;
            }
            if ("ack".equals(value)) {
                return ACK;
            }
            throw new ProtocolException("Unsupported message type: " + value);
        }
    }

    private final MessageType type;
    private final boolean isDndOn;
    private final long stateVersion;
    private final long messageCounter;

    public ProtocolMessage(MessageType type, boolean isDndOn, long stateVersion, long messageCounter)
            throws ProtocolException {
        if (type == null || stateVersion < 0 || messageCounter < 1) {
            throw new ProtocolException("Invalid message field values");
        }
        this.type = type;
        this.isDndOn = isDndOn;
        this.stateVersion = stateVersion;
        this.messageCounter = messageCounter;
    }

    public MessageType getType() {
        return type;
    }

    public boolean isDndOn() {
        return isDndOn;
    }

    public long getStateVersion() {
        return stateVersion;
    }

    public long getMessageCounter() {
        return messageCounter;
    }

    public byte[] encodeJson() {
        String json = "{\"type\":\"" + type.getWireValue()
                + "\",\"isDndOn\":" + (isDndOn ? "true" : "false")
                + ",\"stateVersion\":" + stateVersion
                + ",\"messageCounter\":" + messageCounter + "}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    public static ProtocolMessage decodeJson(byte[] utf8Bytes) throws ProtocolException {
        if (utf8Bytes == null || utf8Bytes.length == 0) {
            throw new ProtocolException("Empty JSON payload");
        }
        String text = new String(utf8Bytes, StandardCharsets.UTF_8);
        StrictFlatJsonParser parser = new StrictFlatJsonParser(text);
        Map<String, Object> fields = parser.parseObject();
        if (fields.size() != 4) {
            throw new ProtocolException("Expected exactly 4 JSON fields");
        }

        Object rawType = fields.get("type");
        Object rawIsDndOn = fields.get("isDndOn");
        Object rawStateVersion = fields.get("stateVersion");
        Object rawMessageCounter = fields.get("messageCounter");

        if (!(rawType instanceof String)
                || !(rawIsDndOn instanceof Boolean)
                || !(rawStateVersion instanceof Long)
                || !(rawMessageCounter instanceof Long)) {
            throw new ProtocolException("Invalid JSON field types");
        }

        return new ProtocolMessage(
                MessageType.fromWireValue((String) rawType),
                (Boolean) rawIsDndOn,
                (Long) rawStateVersion,
                (Long) rawMessageCounter);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ProtocolMessage)) {
            return false;
        }
        ProtocolMessage that = (ProtocolMessage) other;
        return isDndOn == that.isDndOn
                && stateVersion == that.stateVersion
                && messageCounter == that.messageCounter
                && type == that.type;
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, isDndOn, stateVersion, messageCounter);
    }

    @Override
    public String toString() {
        return new String(encodeJson(), StandardCharsets.UTF_8);
    }

    /**
     * Strict parser accepting only a flat JSON object containing string, boolean, or integer values.
     */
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
                if (separator == '}') {
                    break;
                }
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
            if (next == '"') {
                return parseString();
            }
            if (next == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (next == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (next == '-' || (next >= '0' && next <= '9')) {
                return parseStrictLong();
            }
            throw new ProtocolException("Unsupported JSON value token");
        }

        private String parseString() throws ProtocolException {
            expectChar('"');
            StringBuilder builder = new StringBuilder();
            while (position < input.length()) {
                char character = input.charAt(position++);
                if (character == '"') {
                    return builder.toString();
                }
                if (character == '\\' || character < 0x20) {
                    throw new ProtocolException("Unexpected escape or control character in JSON string");
                }
                builder.append(character);
            }
            throw new ProtocolException("Unterminated JSON string");
        }

        private Long parseStrictLong() throws ProtocolException {
            int start = position;
            if (peekChar() == '-') {
                position++;
            }
            if (position >= input.length() || !isDigit(input.charAt(position))) {
                throw new ProtocolException("Invalid JSON integer");
            }
            if (input.charAt(position) == '0') {
                position++;
                if (position < input.length() && isDigit(input.charAt(position))) {
                    throw new ProtocolException("Leading zero not allowed in JSON integer");
                }
            } else {
                while (position < input.length() && isDigit(input.charAt(position))) {
                    position++;
                }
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
                throw new ProtocolException("Expected '" + expected + "' but found '" + actual + "'");
            }
        }

        private char readChar() throws ProtocolException {
            if (position >= input.length()) {
                throw new ProtocolException("Unexpected end of JSON input");
            }
            return input.charAt(position++);
        }

        private char peekChar() throws ProtocolException {
            if (position >= input.length()) {
                throw new ProtocolException("Unexpected end of JSON input");
            }
            return input.charAt(position);
        }

        private void skipWhitespace() {
            while (position < input.length()) {
                char character = input.charAt(position);
                if (character == ' ' || character == '\t' || character == '\r' || character == '\n') {
                    position++;
                } else {
                    break;
                }
            }
        }

        private void ensureEnd() throws ProtocolException {
            if (position != input.length()) {
                throw new ProtocolException("Trailing characters after JSON object");
            }
        }

        private boolean isDigit(char character) {
            return character >= '0' && character <= '9';
        }
    }
}
