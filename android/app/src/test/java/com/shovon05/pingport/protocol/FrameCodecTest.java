package com.shovon05.pingport.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class FrameCodecTest {
    private static ProtocolKeys createKeys() throws Exception {
        byte[] secret = new byte[32];
        for (int i = 0; i < 32; i++) {
            secret[i] = (byte) i;
        }
        return new ProtocolKeys(secret);
    }

    @Test
    public void tamperedByteIsRejected() throws Exception {
        ProtocolKeys keys = createKeys();
        ProtocolMessage message = new ProtocolMessage(ProtocolMessage.MessageType.STATE, true, 1, 1);
        byte[] frame = FrameCodec.encode(message, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        frame[frame.length - 20] ^= 0x01;

        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(frame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 0));
    }

    @Test
    public void wrongVersionAndWrongSenderAreRejected() throws Exception {
        ProtocolKeys keys = createKeys();
        ProtocolMessage message = new ProtocolMessage(ProtocolMessage.MessageType.STATE, true, 1, 1);
        byte[] badVersion = FrameCodec.encode(message, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        badVersion[2] = 2;
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(badVersion, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 0));

        byte[] badSender = FrameCodec.encode(message, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        badSender[3] = ProtocolKeys.SENDER_PHONE;
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(badSender, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 0));
    }

    @Test
    public void wrongKeyIsRejected() throws Exception {
        ProtocolKeys keysA = createKeys();
        byte[] otherSecret = new byte[32];
        for (int i = 0; i < 32; i++) {
            otherSecret[i] = (byte) (i + 1);
        }
        ProtocolKeys keysB = new ProtocolKeys(otherSecret);
        ProtocolMessage message = new ProtocolMessage(ProtocolMessage.MessageType.STATE, false, 2, 4);
        byte[] frame = FrameCodec.encode(message, ProtocolKeys.SENDER_PHONE, keysA.getPhoneToMacKey());

        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(frame, ProtocolKeys.SENDER_PHONE, keysB.getPhoneToMacKey(), 0));
    }

    @Test
    public void replayedAndEqualCounterAreRejected() throws Exception {
        ProtocolKeys keys = createKeys();
        ProtocolMessage message = new ProtocolMessage(ProtocolMessage.MessageType.STATE, true, 3, 10);
        byte[] frame = FrameCodec.encode(message, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());

        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(frame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 10));
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(frame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 11));
    }

    @Test
    public void oversizedAndUndersizedFramesAreRejected() throws Exception {
        ProtocolKeys keys = createKeys();
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.validatePayloadLength(ProtocolKeys.MAXIMUM_PAYLOAD_BYTES + 1));
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.validatePayloadLength(ProtocolKeys.MINIMUM_PAYLOAD_BYTES - 1));

        byte[] oversized = new byte[ProtocolKeys.MAXIMUM_FRAME_BYTES + 1];
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.decode(oversized, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 0));

        // Stream reader must reject oversized prefix (> 65500) before reading body
        byte[] hugeHeader = new byte[] { (byte) 0xFF, (byte) 0xFE };
        assertThrows(
                ProtocolException.class,
                () -> FrameCodec.readFrameFromStream(new ByteArrayInputStream(hugeHeader)));
    }

    @Test
    public void strictJsonRejectsInvalidPayloads() {
        String[] badPayloads = new String[] {
                "{\"type\":\"state\",\"isDndOn\":1,\"stateVersion\":1,\"messageCounter\":1}",
                "{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1.0,\"messageCounter\":1}",
                "{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":1,\"extra\":0}",
                "{\"type\":\"ping\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":1}",
                "{\"type\":\"state\",\"isDndOn\":true,\"stateVersion\":1,\"messageCounter\":0}"
        };
        for (String payload : badPayloads) {
            assertThrows(
                    ProtocolException.class,
                    () -> ProtocolMessage.decodeJson(payload.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    public void pairingStringRoundTripAndIpv6() throws Exception {
        byte[] secret = new byte[32];
        for (int i = 0; i < 32; i++) {
            secret[i] = (byte) (255 - i);
        }
        PairingString original = new PairingString(secret, "shovons-mac.local", 47820);
        PairingString parsed = PairingString.parse(original.format());
        assertEquals(original.getHost(), parsed.getHost());
        assertEquals(original.getPort(), parsed.getPort());

        PairingString ipv6 = PairingString.parse(
                "pingport1:" + original.format().split(":")[1] + ":[fe80::1]:47820");
        assertEquals("fe80::1", ipv6.getHost());
        assertEquals(47820, ipv6.getPort());

        PairingString legacyAms = PairingString.parse(
                "ams1:" + original.format().split(":")[1] + ":shovons-mac.local:47820");
        assertEquals("shovons-mac.local", legacyAms.getHost());
        assertEquals(47820, legacyAms.getPort());
        assertEquals(true, legacyAms.format().startsWith("pingport1:"));

        assertThrows(ProtocolException.class, () -> PairingString.parse("pingport2:bad:host:47820"));
        assertThrows(ProtocolException.class, () -> PairingString.parse("pingport1:AQID:host:47820"));
        assertThrows(
                ProtocolException.class,
                () -> PairingString.parse("pingport1:" + original.format().split(":")[1] + ":host:99999"));
    }
}
