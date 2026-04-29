package com.akselglyholt.velocityLimboHandler.auth;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.CodeVerifier;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.DefaultCodeVerifier;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;
import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.time.TimeProvider;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Tiny facade around dev.samstevens.totp providing the methods we actually use.
 */
public final class TotpService {
    private static final int DEFAULT_WINDOW = 1;

    private final SecretGenerator secretGenerator;
    private final CodeVerifier verifier;

    public TotpService() {
        this.secretGenerator = new DefaultSecretGenerator();
        CodeGenerator codeGenerator = new DefaultCodeGenerator();
        TimeProvider timeProvider = new SystemTimeProvider();
        DefaultCodeVerifier defaultVerifier = new DefaultCodeVerifier(codeGenerator, timeProvider);
        defaultVerifier.setAllowedTimePeriodDiscrepancy(DEFAULT_WINDOW);
        this.verifier = defaultVerifier;
    }

    public String generateSecret() {
        return secretGenerator.generate();
    }

    public boolean verify(String secret, String code) {
        if (secret == null || code == null) return false;
        String cleaned = code.replace(" ", "").trim();
        if (cleaned.isEmpty()) return false;
        return verifier.isValidCode(secret, cleaned);
    }

    public String provisioningUri(String issuer, String accountName, String secret) {
        String encodedIssuer = URLEncoder.encode(issuer, StandardCharsets.UTF_8);
        String encodedAccount = URLEncoder.encode(accountName, StandardCharsets.UTF_8);
        return "otpauth://totp/" + encodedIssuer + ":" + encodedAccount
                + "?secret=" + secret
                + "&issuer=" + encodedIssuer
                + "&algorithm=SHA1&digits=6&period=30";
    }
}
