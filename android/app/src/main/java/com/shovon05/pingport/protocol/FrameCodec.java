package com.shovon05.pingport.protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encodes and decodes encrypted wire frames:
 * [2-byte big-endian length][1-byte version][1-byte sender][12-byte nonce][AES-256-GCM ciphertext+tag]
 */
public final class FrameCodec {
    private static final String CIPHER_ALGORITHM = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final int AUTHENTICATION_TAG_BITS = ProtocolKeys.AUTHENTICATION_TAG_LENGTH * 8;

    private FrameCodec() {}

    public static byte[] encode(ProtocolMessage message, byte sender, byte[] key) throws ProtocolException {
        return encode(message, sender, key, ProtocolKeys.generateRandomBytes(ProtocolKeys.NONCE_LENGTH));
    }

    public static byte[] encode(ProtocolMessage message, byte sender, byte[] key, byte[] nonce)
            throws ProtocolException {
        if (sender != ProtocolKeys.SENDER_MAC && sender != ProtocolKeys.SENDER_PHONE) {
            throw new ProtocolException("Unexpected sender byte: " + sender);
        }
        if (key == null || key.length != ProtocolKeys.DERIVED_KEY_LENGTH) {
            throw new ProtocolException("Key must be 32 bytes");
        }
        if (nonce == null || nonce.length != ProtocolKeys.NONCE_LENGTH) {
            throw new ProtocolException("Nonce must be 12 bytes");
        }

        byte[] associatedData = new byte[] { ProtocolKeys.VERSION, sender };
        byte[] plaintext = message.encodeJson();
        byte[] ciphertextAndTag;
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, KEY_ALGORITHM),
                    new GCMParameterSpec(AUTHENTICATION_TAG_BITS, nonce));
            cipher.updateAAD(associatedData);
            ciphertextAndTag = cipher.doFinal(plaintext);
        } catch (GeneralSecurityException exception) {
            throw new ProtocolException("AES-256-GCM encryption failed", exception);
        }

        int payloadLength = ProtocolKeys.HEADER_LENGTH + ProtocolKeys.NONCE_LENGTH + ciphertextAndTag.length;
        validatePayloadLength(payloadLength);

        byte[] frame = new byte[ProtocolKeys.LENGTH_PREFIX_LENGTH + payloadLength];
        frame[0] = (byte) ((payloadLength >> 8) & 0xFF);
        frame[1] = (byte) (payloadLength & 0xFF);
        frame[2] = ProtocolKeys.VERSION;
        frame[3] = sender;
        System.arraycopy(nonce, 0, frame, 4, ProtocolKeys.NONCE_LENGTH);
        System.arraycopy(ciphertextAndTag, 0, frame, 16, ciphertextAndTag.length);
        return frame;
    }

    public static void validatePayloadLength(int payloadLength) throws ProtocolException {
        if (payloadLength < ProtocolKeys.MINIMUM_PAYLOAD_BYTES) {
            throw new ProtocolException("Frame is shorter than minimum allowed size");
        }
        if (payloadLength > ProtocolKeys.MAXIMUM_PAYLOAD_BYTES) {
            throw new ProtocolException("Frame exceeds 4096-byte maximum");
        }
    }

    public static ProtocolMessage decode(
            byte[] frameData, byte expectedSender, byte[] key, long lastAcceptedCounter)
            throws ProtocolException {
        if (frameData == null || frameData.length < ProtocolKeys.MINIMUM_FRAME_BYTES) {
            throw new ProtocolException("Frame is shorter than minimum allowed size");
        }
        if (frameData.length > ProtocolKeys.MAXIMUM_FRAME_BYTES) {
            throw new ProtocolException("Frame exceeds 4096-byte maximum");
        }
        if (key == null || key.length != ProtocolKeys.DERIVED_KEY_LENGTH) {
            throw new ProtocolException("Key must be 32 bytes");
        }

        int declaredPayloadLength = ((frameData[0] & 0xFF) << 8) | (frameData[1] & 0xFF);
        validatePayloadLength(declaredPayloadLength);
        if (declaredPayloadLength != frameData.length - ProtocolKeys.LENGTH_PREFIX_LENGTH) {
            throw new ProtocolException("Frame length prefix does not match bytes received");
        }

        byte version = frameData[2];
        if (version != ProtocolKeys.VERSION) {
            throw new ProtocolException("Unsupported protocol version: " + version);
        }

        byte sender = frameData[3];
        if (sender != expectedSender) {
            throw new ProtocolException("Unexpected sender byte: " + sender);
        }

        byte[] nonce = Arrays.copyOfRange(frameData, 4, 4 + ProtocolKeys.NONCE_LENGTH);
        byte[] ciphertextAndTag = Arrays.copyOfRange(frameData, 16, frameData.length);
        byte[] associatedData = new byte[] { version, sender };

        byte[] plaintext;
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, KEY_ALGORITHM),
                    new GCMParameterSpec(AUTHENTICATION_TAG_BITS, nonce));
            cipher.updateAAD(associatedData);
            plaintext = cipher.doFinal(ciphertextAndTag);
        } catch (GeneralSecurityException exception) {
            throw new ProtocolException("AES-256-GCM authentication failed", exception);
        }

        ProtocolMessage message = ProtocolMessage.decodeJson(plaintext);
        if (message.getMessageCounter() <= lastAcceptedCounter) {
            throw new ProtocolException(
                    "Replayed message counter " + message.getMessageCounter() + " <= " + lastAcceptedCounter);
        }
        return message;
    }

    /**
     * Reads one framed packet from a stream, validating the 2-byte length prefix before allocating.
     */
    public static byte[] readFrameFromStream(InputStream inputStream)
            throws IOException, ProtocolException {
        byte[] lengthPrefix = readFully(inputStream, ProtocolKeys.LENGTH_PREFIX_LENGTH);
        int payloadLength = ((lengthPrefix[0] & 0xFF) << 8) | (lengthPrefix[1] & 0xFF);
        validatePayloadLength(payloadLength);
        byte[] payload = readFully(inputStream, payloadLength);

        byte[] completeFrame = new byte[ProtocolKeys.LENGTH_PREFIX_LENGTH + payloadLength];
        completeFrame[0] = lengthPrefix[0];
        completeFrame[1] = lengthPrefix[1];
        System.arraycopy(payload, 0, completeFrame, ProtocolKeys.LENGTH_PREFIX_LENGTH, payloadLength);
        return completeFrame;
    }

    private static byte[] readFully(InputStream inputStream, int byteCount) throws IOException {
        byte[] buffer = new byte[byteCount];
        int offset = 0;
        while (offset < byteCount) {
            int bytesRead = inputStream.read(buffer, offset, byteCount - offset);
            if (bytesRead < 0) {
                throw new EOFException("Stream ended before full frame was read");
            }
            offset += bytesRead;
        }
        return buffer;
    }
}
