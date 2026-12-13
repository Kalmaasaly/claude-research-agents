package com.researchagents.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

/** Creating API keys and comparing them by their SHA-256 hash. */
public final class ApiKeys {

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    /** A new random API key: {@code rd_} followed by 48 hex characters (192 bits). */
    public static String newKey() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return "rd_" + HexFormat.of().formatHex(bytes);
    }

    /** SHA-256 of {@code value} (surrounding spaces removed), as 64 lowercase hex characters. */
    public static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.strip().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Whether {@code key} hashes to {@code expectedSha256}, compared in constant time. */
    public static boolean matches(String key, String expectedSha256) {
        if (key == null || key.isBlank() || expectedSha256 == null || expectedSha256.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(sha256(key).getBytes(StandardCharsets.US_ASCII),
                expectedSha256.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }
}
