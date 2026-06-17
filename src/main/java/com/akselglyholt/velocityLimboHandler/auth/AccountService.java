package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.akselglyholt.velocityLimboHandler.storage.model.AuditEvent;
import de.mkammerer.argon2.Argon2;
import de.mkammerer.argon2.Argon2Factory;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * High-level operations on {@link Account} records. Handles password hashing, verification,
 * registration, and logs audit events.
 *
 * <p>All per-route-sensitive parameters (Argon2 cost, email requirement, lockout
 * thresholds) are passed in at call sites as {@link AuthPolicy}. The default policy stored
 * on this service is only used when a caller does not yet have a route-specific policy
 * (e.g. pruning or background tasks).
 */
public final class AccountService {
    private final AccountRepository repository;
    private final AuthPolicy defaultPolicy;
    private final Argon2 argon2;

    public AccountService(AccountRepository repository, AuthPolicy defaultPolicy) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.defaultPolicy = Objects.requireNonNull(defaultPolicy, "defaultPolicy");
        this.argon2 = Argon2Factory.createAdvanced(Argon2Factory.Argon2Types.ARGON2id);
    }

    public AuthPolicy defaultPolicy() {
        return defaultPolicy;
    }

    public Optional<Account> findByUsername(String username) {
        return repository.findByUsername(username);
    }

    public Optional<Account> findByUuid(UUID uuid) {
        return repository.findByUuid(uuid);
    }

    public boolean isReserved(String username) {
        return repository.isReserved(username.toLowerCase(Locale.ROOT));
    }

    public void reserveName(String username, String reason) {
        repository.reserveName(username, reason);
    }

    public RegistrationResult register(UUID uuid, String username, char[] password, String email, String ip,
                                       AuthPolicy policy) {
        AuthPolicy effective = policy == null ? defaultPolicy : policy;
        if (!ValidationRules.isValidUsername(username)) {
            return RegistrationResult.failure("invalid-username");
        }
        if (!ValidationRules.isValidPassword(password)) {
            return RegistrationResult.failure("weak-password");
        }
        if (email != null && !email.isEmpty() && !ValidationRules.isValidEmail(email)) {
            return RegistrationResult.failure("invalid-email");
        }
        if (effective.requireEmail() && (email == null || email.isEmpty())) {
            return RegistrationResult.failure("email-required");
        }

        Optional<Account> existingByUuid = repository.findByUuid(uuid);
        if (existingByUuid.isPresent()) {
            Account current = existingByUuid.get();
            if (current.premium() && !current.hasPassword()) {
                return upgradePremiumWithPassword(current, password, email, ip, effective);
            }
            return RegistrationResult.failure("already-registered");
        }
        Optional<Account> existing = repository.findByUsername(username);
        if (existing.isPresent()) {
            return RegistrationResult.failure("username-taken");
        }
        if (isReserved(username)) {
            return RegistrationResult.failure("name-reserved");
        }

        String hash = hashPassword(password, effective.argon2());
        Instant now = Instant.now();
        Account account = new Account(
                uuid,
                username,
                false,
                hash,
                (email == null || email.isEmpty()) ? null : email,
                null,
                now,
                now,
                null,
                ip,
                null
        );
        repository.insert(account);
        repository.logAudit(AuditEvent.REGISTER, uuid, username, ip, null, null);
        return RegistrationResult.success(account);
    }

    private RegistrationResult upgradePremiumWithPassword(Account current, char[] password,
                                                          String email, String ip,
                                                          AuthPolicy effective) {
        String hash = hashPassword(password, effective.argon2());
        repository.updatePassword(current.uuid(), hash);
        String normalizedEmail = (email == null || email.isEmpty()) ? null : email;
        if (normalizedEmail != null && (current.email() == null || current.email().isEmpty())) {
            repository.updateEmail(current.uuid(), normalizedEmail);
        }
        repository.logAudit(AuditEvent.REGISTER, current.uuid(), current.username(), ip, null,
                "premium-password-set");
        Account refreshed = repository.findByUuid(current.uuid()).orElse(current);
        return RegistrationResult.success(refreshed);
    }

    public Account upsertPremium(UUID uuid, String username, String ip) {
        Optional<Account> byUuid = repository.findByUuid(uuid);
        if (byUuid.isPresent()) {
            Account current = byUuid.get();
            if (!current.username().equals(username)) {
                repository.updateUsername(uuid, username);
            }
            repository.recordLogin(uuid, ip, current.lastServer());
            return current;
        }
        Instant now = Instant.now();
        Account account = new Account(uuid, username, true, null, null, null, now, now, now, ip, null);
        repository.insert(account);
        repository.logAudit(AuditEvent.PREMIUM_LINK, uuid, username, ip, null, null);
        return account;
    }

    /**
     * Hand the ownership of a registered cracked row over to the matching Mojang-premium UUID.
     * Called when {@code allow-premium-takeover: true} and the real Mojang owner arrives.
     *
     * <p>Destructive by design: password, email, TOTP and all trusted sessions for the prior
     * cracked row are wiped, and the new row is a fresh premium account re-keyed to the
     * Mojang UUID. An {@link AuditEvent#PREMIUM_TAKEOVER} record is written with both UUIDs.
     */
    public Account transferToPremium(UUID oldCrackedUuid, UUID newPremiumUuid, String username, String ip) {
        Objects.requireNonNull(newPremiumUuid, "newPremiumUuid");
        Objects.requireNonNull(username, "username");

        if (oldCrackedUuid != null && !oldCrackedUuid.equals(newPremiumUuid)) {
            repository.invalidateTrustedSessions(oldCrackedUuid);
            repository.deleteAccount(oldCrackedUuid);
        }

        Instant now = Instant.now();
        Account account = new Account(newPremiumUuid, username, true, null, null, null, now, now, now, ip, null);
        repository.insert(account);
        repository.logAudit(AuditEvent.PREMIUM_TAKEOVER, newPremiumUuid, username, ip, null,
                oldCrackedUuid == null ? null : "from=" + oldCrackedUuid);
        return account;
    }

    public boolean verifyPassword(Account account, char[] password) {
        if (account.passwordHash() == null) return false;
        try {
            return argon2.verify(account.passwordHash(), password);
        } finally {
            argon2.wipeArray(password);
        }
    }

    public void changePassword(UUID uuid, char[] newPassword, String ip, AuthPolicy policy) {
        AuthPolicy effective = policy == null ? defaultPolicy : policy;
        if (!ValidationRules.isValidPassword(newPassword)) {
            throw new IllegalArgumentException("weak-password");
        }
        String hash = hashPassword(newPassword, effective.argon2());
        repository.updatePassword(uuid, hash);
        repository.logAudit(AuditEvent.PASSWORD_CHANGE, uuid, null, ip, null, null);
    }

    public void setEmail(UUID uuid, String email, String ip) {
        if (email != null && !email.isEmpty() && !ValidationRules.isValidEmail(email)) {
            throw new IllegalArgumentException("invalid-email");
        }
        repository.updateEmail(uuid, (email == null || email.isEmpty()) ? null : email);
        repository.logAudit(AuditEvent.EMAIL_CHANGE, uuid, null, ip, null, null);
    }

    public void setTotpSecret(UUID uuid, String secret, String ip) {
        repository.updateTotpSecret(uuid, secret);
        repository.logAudit(secret == null ? AuditEvent.TOTP_DISABLE : AuditEvent.TOTP_ENABLE,
                uuid, null, ip, null, null);
    }

    public void recordLoginSuccess(UUID uuid, String ip, String lastServer) {
        repository.recordLogin(uuid, ip, lastServer);
        repository.logAudit(AuditEvent.LOGIN_OK, uuid, null, ip, null, null);
    }

    public void recordLoginFailure(UUID uuid, String username, String ip, String reason) {
        repository.logAudit(AuditEvent.LOGIN_FAIL, uuid, username, ip, null, reason);
    }

    public void recordLogout(UUID uuid, String ip) {
        repository.logAudit(AuditEvent.LOGOUT, uuid, null, ip, null, null);
    }

    public boolean isLockedOut(UUID uuid, AuthPolicy policy) {
        AuthPolicy.LimitsPolicy limits = (policy == null ? defaultPolicy : policy).limits();
        if (limits.maxLoginAttempts() <= 0) return false;
        Instant since = Instant.now().minus(limits.lockoutDuration());
        return repository.countRecentFailures(uuid, since) >= limits.maxLoginAttempts();
    }

    /** Count of failed logins in the current lockout window (includes failures just recorded). */
    public int failedAttemptsInLockoutWindow(UUID uuid, AuthPolicy policy) {
        AuthPolicy.LimitsPolicy limits = (policy == null ? defaultPolicy : policy).limits();
        if (limits.maxLoginAttempts() <= 0) return 0;
        Instant since = Instant.now().minus(limits.lockoutDuration());
        return repository.countRecentFailures(uuid, since);
    }

    /**
     * Remaining wrong-password attempts before lockout after the current failure count is applied.
     * {@code Integer.MAX_VALUE} means lockout is disabled ({@code maxLoginAttempts <= 0}).
     */
    public int remainingLoginAttemptsBeforeLockout(UUID uuid, AuthPolicy policy) {
        AuthPolicy.LimitsPolicy limits = (policy == null ? defaultPolicy : policy).limits();
        int max = limits.maxLoginAttempts();
        if (max <= 0) {
            return Integer.MAX_VALUE;
        }
        int fails = failedAttemptsInLockoutWindow(uuid, policy);
        return Math.max(0, max - fails);
    }

    public void recordLastServer(UUID uuid, String serverName) {
        repository.recordLastServer(uuid, serverName);
    }

    public String hashPassword(char[] password, AuthPolicy.Argon2Policy policy) {
        AuthPolicy.Argon2Policy effective = policy == null ? defaultPolicy.argon2() : policy;
        try {
            return argon2.hash(effective.iterations(), effective.memoryKb(),
                    effective.parallelism(), password);
        } finally {
            argon2.wipeArray(password);
        }
    }

    public record RegistrationResult(boolean success, String errorCode, Account account) {
        public static RegistrationResult success(Account account) {
            return new RegistrationResult(true, null, account);
        }
        public static RegistrationResult failure(String code) {
            return new RegistrationResult(false, code, null);
        }
    }
}
