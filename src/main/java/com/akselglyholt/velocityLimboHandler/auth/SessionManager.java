package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;
import com.akselglyholt.velocityLimboHandler.storage.model.AuditEvent;
import com.akselglyholt.velocityLimboHandler.storage.model.TrustedSession;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks live authenticated players (in-memory) and manages persistent trusted sessions
 * in the DB for the "remember me" flow.
 *
 * <p>Trusted-session parameters (enabled, TTL, IP binding, eagler cookie) come from the
 * player's route policy and are passed in by the caller at each call site.
 */
public final class SessionManager {
    private final AccountRepository repository;
    private final Set<UUID> authenticated = ConcurrentHashMap.newKeySet();
    private final Set<UUID> awaitingTotp = ConcurrentHashMap.newKeySet();

    public SessionManager(AccountRepository repository) {
        this.repository = repository;
    }

    public boolean isAuthenticated(UUID uuid) {
        return authenticated.contains(uuid);
    }

    public void markAuthenticated(UUID uuid) {
        authenticated.add(uuid);
        awaitingTotp.remove(uuid);
    }

    public void clear(UUID uuid) {
        authenticated.remove(uuid);
        awaitingTotp.remove(uuid);
    }

    public void markAwaitingTotp(UUID uuid) {
        awaitingTotp.add(uuid);
    }

    public boolean isAwaitingTotp(UUID uuid) {
        return awaitingTotp.contains(uuid);
    }

    public Optional<TrustedSession> findTrustedSession(UUID uuid, String ip, String eaglerCookie,
                                                       AuthPolicy.SessionPolicy policy) {
        if (policy == null || !policy.enabled()) return Optional.empty();
        if (policy.bindIp() && ip == null) return Optional.empty();
        String ipKey = policy.bindIp() ? ip : (ip == null ? "*" : ip);
        String cookieHash = (policy.useEaglerCookie() && eaglerCookie != null) ? sha256(eaglerCookie) : null;
        return repository.findTrustedSession(uuid, ipKey, cookieHash);
    }

    public void trust(UUID uuid, String ip, String eaglerCookie, AuthPolicy.SessionPolicy policy) {
        if (policy == null || !policy.enabled()) return;
        if (policy.bindIp() && ip == null) return;
        Duration ttl = policy.ttl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) return;
        Instant expiresAt = Instant.now().plus(ttl);
        String ipKey = policy.bindIp() ? ip : (ip == null ? "*" : ip);
        String cookieHash = (policy.useEaglerCookie() && eaglerCookie != null) ? sha256(eaglerCookie) : null;
        repository.insertTrustedSession(uuid, ipKey, cookieHash, expiresAt);
        repository.logAudit(AuditEvent.SESSION_TRUST, uuid, null, ip, null, null);
    }

    public void forgetAllTrusts(UUID uuid) {
        repository.invalidateTrustedSessions(uuid);
    }

    public int pruneExpiredSessions() {
        return repository.pruneExpiredTrustedSessions();
    }

    static String sha256(String input) {
        if (input == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
