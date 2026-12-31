package com.shovon05.pingport.protocol;

import java.util.Base64;

/**
 * Formats and parses pairing strings:
 * pingport1:&lt;base64url-secret&gt;:&lt;mac-hostname.local&gt;:&lt;mac-port&gt;
 * Also accepts legacy ams1: strings for backward compatibility.
 */
public final class PairingString {
    private final byte[] secret;
    private final String host;
    private final int port;

    public PairingString(byte[] secret, String host, int port) throws ProtocolException {
        if (secret == null || secret.length != ProtocolKeys.SECRET_LENGTH) {
            throw new ProtocolException("Pairing secret must be 32 bytes");
        }
        if (host == null || host.trim().isEmpty() || port < 1 || port > 65535) {
            throw new ProtocolException("Invalid pairing host or port");
        }
        this.secret = secret.clone();
        this.host = host.trim();
        this.port = port;
    }

    public byte[] getSecret() {
        return secret.clone();
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String format() {
        String encodedSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return ProtocolKeys.PAIRING_SCHEME + ":" + encodedSecret + ":" + host + ":" + port;
    }

    public static PairingString parse(String rawValue) throws ProtocolException {
        if (rawValue == null) {
            throw new ProtocolException("Pairing string is null");
        }
        String trimmed = rawValue.trim();
        String primaryPrefix = ProtocolKeys.PAIRING_SCHEME + ":";
        String legacyPrefix = ProtocolKeys.LEGACY_PAIRING_SCHEME + ":";
        String remainder;
        if (trimmed.startsWith(primaryPrefix)) {
            remainder = trimmed.substring(primaryPrefix.length());
        } else if (trimmed.startsWith(legacyPrefix)) {
            // Backward compatibility with legacy AMS pairing strings.
            remainder = trimmed.substring(legacyPrefix.length());
        } else {
            throw new ProtocolException("Pairing string must start with pingport1: (or legacy ams1:)");
        }
        int firstColon = remainder.indexOf(':');
        if (firstColon <= 0) {
            throw new ProtocolException("Missing pairing secret separator");
        }
        String secretPart = remainder.substring(0, firstColon);
        String hostAndPort = remainder.substring(firstColon + 1);

        int lastColon = hostAndPort.lastIndexOf(':');
        if (lastColon <= 0 || lastColon == hostAndPort.length() - 1) {
            throw new ProtocolException("Missing host or port in pairing string");
        }
        String hostPart = hostAndPort.substring(0, lastColon);
        String portPart = hostAndPort.substring(lastColon + 1);
        if (hostPart.startsWith("[") && hostPart.endsWith("]")) {
            hostPart = hostPart.substring(1, hostPart.length() - 1);
        }

        int parsedPort;
        try {
            parsedPort = Integer.parseInt(portPart);
        } catch (NumberFormatException exception) {
            throw new ProtocolException("Invalid port in pairing string", exception);
        }

        byte[] decodedSecret;
        try {
            decodedSecret = Base64.getUrlDecoder().decode(secretPart);
        } catch (IllegalArgumentException exception) {
            throw new ProtocolException("Invalid base64url secret", exception);
        }
        return new PairingString(decodedSecret, hostPart, parsedPort);
    }
}
