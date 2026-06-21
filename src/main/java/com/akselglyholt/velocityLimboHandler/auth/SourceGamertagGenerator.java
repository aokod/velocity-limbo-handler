package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Objects;

public final class SourceGamertagGenerator {
    static final int BASE_LENGTH = 12;
    static final int SUFFIX_LENGTH = 3;
    static final int MAX_ATTEMPTS = 3;

    private final AccountRepository repository;
    private final GamertagGenerator randomFallback;

    public SourceGamertagGenerator(AccountRepository repository, GamertagGenerator randomFallback) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.randomFallback = Objects.requireNonNull(randomFallback, "randomFallback");
    }

    public String generate(String handshake, String signal) {
        if (handshake == null || handshake.isEmpty()) {
            return randomFallback.generateUnique(candidate -> false);
        }
        if (signal == null || signal.isEmpty()) {
            return randomFallback.generateUnique(candidate -> false);
        }

        String base = baseFor(handshake);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String candidate = base + "_" + suffix(base, signal, attempt);
            if (!ValidationRules.isValidUsername(candidate)) continue;
            if (repository.usernameExists(candidate)) continue;
            if (repository.isReserved(candidate.toLowerCase(Locale.ROOT))) continue;
            return candidate;
        }
        return randomFallback.generateUnique(candidate -> false);
    }

    static String baseFor(String handshake) {
        String lower = handshake.toLowerCase(Locale.ROOT);
        return lower.length() <= BASE_LENGTH ? lower : lower.substring(0, BASE_LENGTH);
    }

    static String suffix(String base, String signal, int attempt) {
        String input = base + ":" + signal + ":" + attempt;
        byte[] digest = sha256(input.getBytes(StandardCharsets.UTF_8));
        // Take 30 bits (enough for 6 base36 digits ~= 11 bits each), then trim to SUFFIX_LENGTH
        // after left-padding so the suffix is always exactly the right length.
        long head = ((long) (digest[0] & 0xFF) << 24)
                | ((long) (digest[1] & 0xFF) << 16)
                | ((long) (digest[2] & 0xFF) << 8)
                | ((long) (digest[3] & 0xFF));
        String encoded = BigInteger.valueOf(head).toString(36);
        if (encoded.length() >= SUFFIX_LENGTH) {
            return encoded.substring(0, SUFFIX_LENGTH);
        }
        StringBuilder padded = new StringBuilder(SUFFIX_LENGTH);
        for (int i = 0; i < SUFFIX_LENGTH - encoded.length(); i++) padded.append('0');
        padded.append(encoded);
        return padded.toString();
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
