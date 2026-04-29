package com.akselglyholt.velocityLimboHandler.storage.model;

import java.time.Instant;
import java.util.UUID;

public record Account(
        UUID uuid,
        String username,
        boolean premium,
        String passwordHash,
        String email,
        String totpSecret,
        Instant createdAt,
        Instant updatedAt,
        Instant lastLoginAt,
        String lastIp,
        String lastServer
) {
    public boolean hasTotp() {
        return totpSecret != null && !totpSecret.isEmpty();
    }

    public boolean hasPassword() {
        return passwordHash != null && !passwordHash.isEmpty();
    }
}
