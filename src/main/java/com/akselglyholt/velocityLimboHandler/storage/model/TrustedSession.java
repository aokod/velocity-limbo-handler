package com.akselglyholt.velocityLimboHandler.storage.model;

import java.time.Instant;
import java.util.UUID;

public record TrustedSession(
        long id,
        UUID accountUuid,
        String ip,
        String eaglerCookieHash,
        Instant createdAt,
        Instant expiresAt
) {
    public boolean isExpired(Instant now) {
        return expiresAt.isBefore(now);
    }
}
