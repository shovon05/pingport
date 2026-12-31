package com.shovon05.pingport.protocol;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protocol constants and RFC 5869 HKDF-SHA256 key derivation matching docs/protocol.md.
 */
public final class ProtocolKeys {
    public static final byte VERSION = 1;
    public static final byte SENDER_MAC = 1;
    public static final byte SENDER_PHONE = 2;

    // Preserved as "ams-v1" for wire-level cryptographic compatibility with v1 AMS pairings.
    public static final byte[] KEY_DERIVATION_SALT = "ams-v1".getBytes(StandardCharsets.UTF_8);
    public static final byte[] MAC_TO_PHONE_INFO = "mac-to-phone".getBytes(StandardCharsets.UTF_8);
    public static final byte[] PHONE_TO_MAC_INFO = "phone-to-mac".getBytes(StandardCharsets.UTF_8);

    public static final int SECRET_LENGTH = 32;
    public static final int DERIVED_KEY_LENGTH = 32;
    public static final int NONCE_LENGTH = 12;
    public static final int AUTHENTICATION_TAG_LENGTH = 16;
    public static final int LENGTH_PREFIX_LENGTH = 2;
    public static final int HEADER_LENGTH = 2; // version (1) + sender (1)
    public static final int MAXIMUM_FRAME_BYTES = 65502;
    public static final int MAXIMUM_PAYLOAD_BYTES = MAXIMUM_FRAME_BYTES - LENGTH_PREFIX_LENGTH;
    public static final int MINIMUM_PAYLOAD_BYTES = HEADER_LENGTH + NONCE_LENGTH + AUTHENTICATION_TAG_LENGTH;
    public static final int MINIMUM_FRAME_BYTES = LENGTH_PREFIX_LENGTH + MINIMUM_PAYLOAD_BYTES;

    public static final int DEFAULT_MAC_PORT = 47820;
    public static final int DEFAULT_PHONE_PORT = 47821;
    public static final String NSD_SERVICE_TYPE = "_pingport._tcp";
    public static final int READ_TIMEOUT_MILLISECONDS = 3000;
    /** One-shot retries after a failed send; a newer send replaces any that are left. */
    public static final int[] SEND_RETRY_DELAYS_SECONDS = {2, 10, 30};
    public static final String PAIRING_SCHEME = "pingport1";
    public static final String LEGACY_PAIRING_SCHEME = "ams1";

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final byte[] macToPhoneKey;
    private final byte[] phoneToMacKey;

    public ProtocolKeys(byte[] pairingSecret) throws ProtocolException {
        if (pairingSecret == null || pairingSecret.length != SECRET_LENGTH) {
            throw new ProtocolException("Pairing secret must be 32 bytes");
        }
        this.macToPhoneKey = deriveHkdfSha256(
                pairingSecret, KEY_DERIVATION_SALT, MAC_TO_PHONE_INFO, DERIVED_KEY_LENGTH);
        this.phoneToMacKey = deriveHkdfSha256(
                pairingSecret, KEY_DERIVATION_SALT, PHONE_TO_MAC_INFO, DERIVED_KEY_LENGTH);
    }

    public byte[] getMacToPhoneKey() {
        return Arrays.copyOf(macToPhoneKey, macToPhoneKey.length);
    }

    public byte[] getPhoneToMacKey() {
        return Arrays.copyOf(phoneToMacKey, phoneToMacKey.length);
    }

    public static byte[] generateRandomBytes(int count) {
        byte[] output = new byte[count];
        SECURE_RANDOM.nextBytes(output);
        return output;
    }

    /**
     * Minimal RFC 5869 HKDF-SHA256 extract + expand (single block is sufficient for 32-byte keys).
     */
    static byte[] deriveHkdfSha256(byte[] inputKeyMaterial, byte[] salt, byte[] info, int outputLength)
            throws ProtocolException {
        try {
            byte[] pseudoRandomKey = hmacSha256(salt, inputKeyMaterial);
            Mac expandMac = Mac.getInstance(HMAC_ALGORITHM);
            expandMac.init(new SecretKeySpec(pseudoRandomKey, HMAC_ALGORITHM));

            byte[] output = new byte[outputLength];
            byte[] previousBlock = new byte[0];
            int copiedBytes = 0;
            int blockIndex = 1;

            while (copiedBytes < outputLength) {
                expandMac.reset();
                expandMac.update(previousBlock);
                expandMac.update(info);
                expandMac.update((byte) blockIndex);
                previousBlock = expandMac.doFinal();

                int bytesToCopy = Math.min(previousBlock.length, outputLength - copiedBytes);
                System.arraycopy(previousBlock, 0, output, copiedBytes, bytesToCopy);
                copiedBytes += bytesToCopy;
                blockIndex++;
            }
            return output;
        } catch (GeneralSecurityException exception) {
            throw new ProtocolException("HKDF-SHA256 derivation failed", exception);
        }
    }

    private static byte[] hmacSha256(byte[] key, byte[] message) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(HMAC_ALGORITHM);
        mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
        return mac.doFinal(message);
    }
}
