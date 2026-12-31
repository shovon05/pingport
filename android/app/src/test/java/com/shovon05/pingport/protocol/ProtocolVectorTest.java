package com.shovon05.pingport.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

public class ProtocolVectorTest {
    private static byte[] fromHex(String hex) {
        byte[] result = new byte[hex.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private static String extractString(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("Missing string key in vector file: " + key);
        }
        return matcher.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private static long extractLong(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(\\d+)");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("Missing long key in vector file: " + key);
        }
        return Long.parseLong(matcher.group(1));
    }

    private static boolean extractBoolean(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("Missing boolean key in vector file: " + key);
        }
        return Boolean.parseBoolean(matcher.group(1));
    }

    private static Path findVectorFile() {
        Path current = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 6 && current != null; i++) {
            Path candidate = current.resolve("testdata/protocol_vectors.json");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate testdata/protocol_vectors.json");
    }

    @Test
    public void sharedProtocolVectorsMatchByteForByte() throws Exception {
        String content = new String(Files.readAllBytes(findVectorFile()), StandardCharsets.UTF_8);

        byte[] secret = fromHex(extractString(content, "pairingSecretHex"));
        ProtocolKeys keys = new ProtocolKeys(secret);
        assertArrayEquals(fromHex(extractString(content, "macToPhoneKeyHex")), keys.getMacToPhoneKey());
        assertArrayEquals(fromHex(extractString(content, "phoneToMacKeyHex")), keys.getPhoneToMacKey());

        String pairingText = extractString(content, "pairingString");
        PairingString parsedPairing = PairingString.parse(pairingText);
        assertArrayEquals(secret, parsedPairing.getSecret());
        assertEquals("macbook.local", parsedPairing.getHost());
        assertEquals(47820, parsedPairing.getPort());
        assertEquals(pairingText, parsedPairing.format());

        String legacyPairingText = extractString(content, "legacyPairingString");
        PairingString parsedLegacy = PairingString.parse(legacyPairingText);
        assertArrayEquals(secret, parsedLegacy.getSecret());
        assertEquals(pairingText, parsedLegacy.format());

        int vectorsStart = content.indexOf("\"vectors\"");
        String vectorsArrayText = content.substring(vectorsStart);
        String[] blocks = vectorsArrayText.split("\\n\\s*\\{\\s*\\n\\s*\"name\"");
        int count = 0;
        for (int i = 1; i < blocks.length; i++) {
            String block = blocks[i];
            byte sender = (byte) extractLong(block, "sender");
            String keyDirection = extractString(block, "keyDirection");
            byte[] key = "macToPhone".equals(keyDirection)
                    ? keys.getMacToPhoneKey()
                    : keys.getPhoneToMacKey();
            byte[] nonce = fromHex(extractString(block, "nonceHex"));
            ProtocolMessage.MessageType type =
                    ProtocolMessage.MessageType.fromWireValue(extractString(block, "type"));
            boolean isDndOn = extractBoolean(block, "isDndOn");
            long stateVersion = extractLong(block, "stateVersion");
            long messageCounter = extractLong(block, "messageCounter");
            String expectedJson = extractString(block, "plaintextJson");
            byte[] expectedFrame = fromHex(extractString(block, "frameHex"));

            ProtocolMessage message = new ProtocolMessage(type, isDndOn, stateVersion, messageCounter);
            assertEquals(expectedJson, new String(message.encodeJson(), StandardCharsets.UTF_8));

            byte[] encodedFrame = FrameCodec.encode(message, sender, key, nonce);
            assertArrayEquals(expectedFrame, encodedFrame);

            ProtocolMessage decoded = FrameCodec.decode(expectedFrame, sender, key, messageCounter - 1);
            assertEquals(message, decoded);
            count++;
        }
        assertEquals(2, count);
    }
}
