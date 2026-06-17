package com.akselglyholt.velocityLimboHandler.auth;

import java.time.Duration;
import java.util.Locale;

/**
 * Per-route authentication policy. Resolved once at PreLogin via {@link AuthRouteTable}
 * and applied to the player for the whole session.
 *
 * <p>The policy is described along orthogonal axes instead of a single mode enum:
 * <ul>
 *     <li>{@link PremiumPolicy}      - whether Mojang-verified clients are required.</li>
 *     <li>{@link CrackedPolicy}      - whether cracked clients are allowed, and for the two
 *                                      sides (registered / unregistered) where the auth
 *                                      gate lives and whether it is mandatory.</li>
 * </ul>
 *
 * <p>Combinations of these axes subsume every old "mode":
 * <pre>
 *   limbo        => cracked.registered.gate=LIMBO,   cracked.unregistered.gate=LIMBO,    both required
 *   backend      => cracked.registered.gate=BACKEND, cracked.unregistered.gate=BACKEND,  both required
 *   disabled     => cracked.enabled=false
 *   premium-only => premium.only=true
 *   hybrid       => registered.gate=LIMBO, unregistered.gate=BACKEND (+ your own required flags)
 * </pre>
 */
public record AuthPolicy(
        PremiumPolicy premium,
        CrackedPolicy cracked,
        boolean allowPremiumTakeover,
        MojangPolicy mojang,
        SessionPolicy session,
        Argon2Policy argon2,
        LimitsPolicy limits,
        boolean requireEmail,
        UsernameConflictPolicy usernameConflicts
) {
    /** Where the pre-gameplay auth gate runs for a given side (registered vs unregistered). */
    public enum GateLocation {
        LIMBO,
        BACKEND;

        public static GateLocation from(String raw) {
            if (raw == null) return LIMBO;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "backend", "target", "server" -> BACKEND;
                default -> LIMBO;
            };
        }

        public String configKey() {
            return this == BACKEND ? "backend" : "limbo";
        }
    }

    public enum MojangFallback {
        OFFLINE,
        REJECT;

        public static MojangFallback from(String raw) {
            if (raw == null) return OFFLINE;
            return raw.trim().equalsIgnoreCase("reject") ? REJECT : OFFLINE;
        }
    }

    /**
     * Premium-side toggle.
     *
     * @param only when true, non-Mojang-verified connections are rejected at PreLogin
     *             (the old {@code premium-only} mode). When false (default), premium
     *             and cracked both coexist subject to the cracked policy.
     */
    public record PremiumPolicy(boolean only) {}

    /**
     * Cracked-side policy. When {@link #enabled} is false, the entire auth subsystem
     * is bypassed for non-premium clients (the old {@code disabled} mode): no account
     * row is written, no commands are gated, no timer is scheduled.
     *
     * <p>When enabled, the two {@link GateSpec}s describe independently what happens
     * to already-registered cracked players vs. players with no account yet.
     */
    public record CrackedPolicy(
            boolean enabled,
            GateSpec registered,
            GateSpec unregistered
    ) {}

    /**
     * @param gate     where the gate runs when {@link #required} is true
     * @param required {@code true}: the player must authenticate before commands / gameplay.
     *                 {@code false}: the player is marked authenticated at PostLogin;
     *                 trusted sessions still apply for registered players, and
     *                 {@code /register} remains available as an opt-in for unregistered ones.
     */
    public record GateSpec(GateLocation gate, boolean required) {}

    /**
     * Settings used during the Mojang premium-name lookup at PreLogin.
     *
     * @param enabled                 master switch; when false the lookup is skipped
     *                                entirely and every connection is treated as cracked
     * @param enforcePremium          when true, Mojang-premium names are promoted to
     *                                {@code forceOnlineMode()} so cracked clients cannot
     *                                impersonate them. When false, cracked clients are
     *                                allowed to present premium names (subject to
     *                                {@link #premiumNameProtection})
     * @param premiumNameProtection   when {@code enforcePremium} is false, this prevents
     *                                cracked clients from claiming premium names that
     *                                already have an account row in the DB
     * @param cacheDuration           how long Mojang lookup results are cached
     * @param timeoutMs               HTTP timeout for Mojang calls
     * @param fallback                what to do when the Mojang API errors out
     */
    public record MojangPolicy(
            boolean enabled,
            boolean enforcePremium,
            boolean premiumNameProtection,
            Duration cacheDuration,
            int timeoutMs,
            MojangFallback fallback
    ) {}

    /** Settings for trusted "remember me" sessions. */
    public record SessionPolicy(
            boolean enabled,
            Duration ttl,
            boolean bindIp,
            boolean useEaglerCookie,
            boolean promptRememberMe
    ) {}

    /** Argon2id cost parameters for password hashing. */
    public record Argon2Policy(
            int memoryKb,
            int iterations,
            int parallelism
    ) {}

    /** Rate-limit / timeout knobs. */
    public record LimitsPolicy(
            int maxLoginAttempts,
            Duration lockoutDuration,
            Duration unauthKickTimeout
    ) {}

    /**
     * What to do when a submitted username hits a particular conflict condition.
     *
     * <ul>
     *     <li>{@link #RENAME} - rewrite the offline UUID to a generated gamertag at the
     *         {@code GameProfileRequestEvent} stage so the real owner of the name is
     *         preserved.</li>
     *     <li>{@link #DENY}   - deny the connection at PreLogin with
     *         {@code auth.preLogin.nameConflict}.</li>
     *     <li>{@link #ALLOW}  - explicitly admit the name as-is; short-circuits any
     *         later rule.</li>
     *     <li>{@link #SKIP}   - the default; move on to the next rule in the table.</li>
     * </ul>
     */
    public enum ConflictAction {
        RENAME,
        DENY,
        ALLOW,
        SKIP;

        public static ConflictAction from(String raw) {
            if (raw == null) return SKIP;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "rename" -> RENAME;
                case "deny", "reject", "kick" -> DENY;
                case "allow", "permit" -> ALLOW;
                default -> SKIP;
            };
        }
    }

    /**
     * Per-route, ordered table of username-conflict rules. The evaluator applies them
     * in the fixed order declared below (most-specific → least-specific) and the first
     * non-{@code SKIP} rule wins. Missing rules default to {@link ConflictAction#SKIP}
     * which simply advances to the next check; if every rule skips (or misses) the
     * name is admitted unchanged.
     *
     * <p><b>Interaction with {@link MojangPolicy#enforcePremium}:</b> when Mojang lookup
     * says the submitted name is premium and {@code enforce-premium} is {@code true},
     * {@link ConflictAction#RENAME} and {@link ConflictAction#ALLOW} outcomes from this
     * table are not applied to that connection: {@link com.akselglyholt.velocityLimboHandler.auth.PreLoginGate}
     * promotes it to an online (Mojang-verified) session instead, so the real account
     * owner is never forced through an offline gamertag rewrite. {@link ConflictAction#DENY}
     * still applies. When {@code enforce-premium} is {@code false}, those actions apply
     * as configured (for example Eaglercraft-style servers where premium names may stay
     * offline).
     *
     * <ul>
     *     <li>{@link #whenRegisteredCracked} - the submitted name has a row in
     *         {@code accounts} with a password hash set. That covers both cracked
     *         rows and premium rows that were upgraded via {@code /register}.
     *     <li>{@link #whenPremiumNameSeen}   - Mojang owns the name <em>and</em> a
     *         <em>premium</em> row exists for that name on this proxy.</li>
     *     <li>{@link #whenAnyNameSeen}       - any row exists for that name in
     *         {@code accounts} (premium or cracked).</li>
     *     <li>{@link #whenMojangPremium}     - Mojang owns the name (no DB requirement).</li>
     * </ul>
     */
    public record UsernameConflictPolicy(
            ConflictAction whenRegisteredCracked,
            ConflictAction whenPremiumNameSeen,
            ConflictAction whenAnyNameSeen,
            ConflictAction whenMojangPremium
    ) {
        public static final UsernameConflictPolicy SKIP_ALL = new UsernameConflictPolicy(
                ConflictAction.SKIP, ConflictAction.SKIP, ConflictAction.SKIP, ConflictAction.SKIP);
    }

    // --------------------------------------------------------------- Convenience

    public boolean isPremiumOnly() {
        return premium.only();
    }

    /** The cracked auth subsystem is off entirely (old {@code disabled} mode). */
    public boolean isCrackedDisabled() {
        return !cracked.enabled();
    }

    /** {@code true} iff {@code /register} or {@code /login} ever apply on this route. */
    public boolean authInteractive() {
        return !premium.only() && cracked.enabled()
                && (cracked.registered().required() || cracked.unregistered().required());
    }

    /**
     * Resolve the gate location for a connected player.
     *
     * @param registered whether the player already has a non-premium account row
     */
    public GateLocation gateFor(boolean registered) {
        return (registered ? cracked.registered() : cracked.unregistered()).gate();
    }

    /**
     * Whether this player must authenticate before commands / gameplay are released.
     * Always {@code false} when the cracked subsystem is disabled.
     */
    public boolean requiredFor(boolean registered) {
        if (!cracked.enabled()) return false;
        return (registered ? cracked.registered() : cracked.unregistered()).required();
    }
}
