package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.akselglyholt.velocityLimboHandler.storage.model.AuditEvent;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.akselglyholt.velocityLimboHandler.managers.HostnameRouting;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.ProxyServer;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.velocitypowered.api.util.GameProfile;
import net.kyori.adventure.text.Component;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Decides, per connection, whether to verify with Mojang (premium) or treat as offline,
 * and whether to allow the connection at all. Resolves the {@link AuthRoute} for the
 * connection (by virtual host, then by target server) once at PreLogin and stashes the
 * decision for the matching {@link GameProfileRequestEvent} and for AuthManager to pick
 * up at PostLogin.
 *
 * <p>Branches:
 * <ul>
 *     <li>{@code policy.premium().only()} - premium only, deny non-premium.</li>
 *     <li>{@code !policy.cracked().enabled()} - {@code forceOfflineMode}, never consult Mojang.</li>
 *     <li>otherwise - the interactive Mojang gate with optional
 *         {@code enforce-premium=false} and {@code premium-name-protection} handling.</li>
 * </ul>
 *
 * <p>The {@link LoginIntent} carries a {@code registered} bit so AuthManager and
 * ConnectionListener can pick the matching {@link AuthPolicy.GateSpec} at PostLogin
 * without a second DB round-trip.
 */
public final class PreLoginGate {
    private final AccountRepository repository;
    private final AccountService accountService;
    private final MojangLookup mojangLookup;
    private final GamertagGenerator gamertagGenerator;
    private final SourceGamertagGenerator sourceGenerator;
    private final AuthRouteTable routeTable;
    private final Map<String, String> hostnameToServer;
    private final ProxyServer proxy;
    private final EaglerIntegration eaglerIntegration;
    private final Logger logger;
    private volatile Messages messages;
    private static final String GENERIC_PRELOGIN_DENY = "&cYou cannot connect to this server.";

    // Remember decisions from PreLoginEvent so GameProfileRequestEvent doesn't have to re-lookup Mojang.
    private final Cache<String, LoginIntent> intents = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(30))
            .maximumSize(2_000)
            .build();

    /**
     * Eagler (and some other front-ends) may use a different string at {@link GameProfileRequestEvent}
     * than at {@link PreLoginEvent}. Weak keys track the live inbound connection so we can still find
     * a pending gamertag rename when the ip/username cache key does not match.
     */
    private final Cache<InboundConnection, String> pendingRenameKeyByConnection = Caffeine.newBuilder()
            .weakKeys()
            .expireAfterWrite(Duration.ofSeconds(45))
            .maximumSize(10_000)
            .build();

    public PreLoginGate(AccountRepository repository,
                        AccountService accountService,
                        MojangLookup mojangLookup,
                        GamertagGenerator gamertagGenerator,
                        AuthRouteTable routeTable,
                        Map<String, String> hostnameToServer,
                        ProxyServer proxy,
                        EaglerIntegration eaglerIntegration,
                        Messages messages,
                        Logger logger) {
        this.repository = repository;
        this.accountService = accountService;
        this.mojangLookup = mojangLookup;
        this.gamertagGenerator = gamertagGenerator;
        this.routeTable = routeTable;
        this.hostnameToServer = hostnameToServer == null ? Map.of() : hostnameToServer;
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.eaglerIntegration = eaglerIntegration;
        this.messages = messages;
        this.logger = logger;
    }

    public void setMessages(Messages messages) {
        this.messages = messages;
    }

    private Component genericPreLoginDeny() {
        return messages.parseResolved(GENERIC_PRELOGIN_DENY);
    }

    @Subscribe
    public void onPreLogin(PreLoginEvent event) {
        String username = event.getUsername();
        InboundConnection connection = event.getConnection();
        String cacheKey = intentKey(connection.getRemoteAddress(), username);
        String virtualHost = extractVirtualHost(connection);
        String mapTarget = HostnameRouting.resolveTargetServerName(
                virtualHost, hostnameToServer, proxy.getConfiguration().getForcedHosts());
        AuthRoute route = routeTable.resolveForPreLogin(virtualHost, () -> mapTarget);
        AuthPolicy policy = route.policy();
        logger.info(String.format(
                "[routing] prelogin user=%s vhost=%s mapTarget=%s route=%s",
                username,
                virtualHost == null ? "(none)" : virtualHost,
                mapTarget == null ? "(none)" : mapTarget,
                route.label()));

        if (!ValidationRules.isValidUsername(username)) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                    messages.disconnect(genericPreLoginDeny(), "auth.preLogin.invalidUsername")));
            intents.put(cacheKey, LoginIntent.rejected(route.label()));
            return;
        }

        if (policy.isPremiumOnly()) {
            handlePremiumOnly(event, username, policy, route.label(), cacheKey);
            return;
        }
        if (policy.isCrackedDisabled()) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
            intents.put(cacheKey, LoginIntent.disabled(route.label()));
            return;
        }
        handleAuthInteractive(event, username, policy, route.label(), cacheKey);
    }

    private void handlePremiumOnly(PreLoginEvent event, String username, AuthPolicy policy,
                                   String routeLabel, String cacheKey) {
        if (!policy.mojang().enabled()) {
            // A premium-only route without Mojang verification cannot distinguish premium
            // from cracked. Deny for safety.
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                    messages.disconnect(genericPreLoginDeny(), "auth.preLogin.premiumOnlyMojangDisabled")));
            intents.put(cacheKey, LoginIntent.rejected(routeLabel));
            return;
        }

        MojangLookup.Result lookup = mojangLookup.lookup(username);

        if (lookup.errored()) {
            if (policy.mojang().fallback() == AuthPolicy.MojangFallback.REJECT) {
                event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                        messages.disconnect(genericPreLoginDeny(), "auth.preLogin.mojangVerifyFailedRetry")));
            } else {
                // "offline" fallback on a premium-only route is still a deny - we cannot admit
                // an unverified offline connection here.
                event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                        messages.disconnect(genericPreLoginDeny(), "auth.preLogin.mojangUnreachablePremiumConfirm")));
            }
            intents.put(cacheKey, LoginIntent.rejected(routeLabel));
            return;
        }

        if (lookup.premium() && lookup.profile().isPresent()) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
            intents.put(cacheKey, LoginIntent.premium(lookup.profile().get().uuid(), routeLabel));
            return;
        }

        event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                messages.disconnect(genericPreLoginDeny(), "auth.preLogin.premiumOnlyRejectCracked")));
        intents.put(cacheKey, LoginIntent.rejected(routeLabel));
    }

    private void handleAuthInteractive(PreLoginEvent event, String username, AuthPolicy policy,
                                       String routeLabel, String cacheKey) {
        InboundConnection connection = event.getConnection();
        Optional<Account> dbAccount = repository.findByUsername(username);
        // "registered" for our purposes means: a row exists with a password hash. That covers
        // both plain cracked rows and premium rows that were upgraded via /register.
        boolean registered = dbAccount.map(Account::hasPassword).orElse(false);
        UUID associatedUuid = dbAccount.map(Account::uuid).orElse(null);
        AuthPolicy.MojangPolicy mojang = policy.mojang();

        if (!mojang.enabled()) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
            intents.put(cacheKey, LoginIntent.cracked(associatedUuid, routeLabel, registered));
            return;
        }

        MojangLookup.Result lookup = mojangLookup.lookup(username);

        if (lookup.errored() && mojang.fallback() == AuthPolicy.MojangFallback.REJECT) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                    messages.disconnect(genericPreLoginDeny(), "auth.preLogin.mojangVerifyFailedRetry")));
            intents.put(cacheKey, LoginIntent.rejected(routeLabel));
            return;
        }

        boolean mojangOwnsName = lookup.premium() && lookup.profile().isPresent();
        ConflictDecision rawDecision = evaluateConflicts(policy.usernameConflicts(), dbAccount, lookup);
        ConflictDecision decision = applyEnforcePremiumSupersession(
                rawDecision, mojangOwnsName, mojang.enforcePremium());
        if (decision != rawDecision) {
            logger.fine("Username-conflicts " + rawDecision + " superseded by enforce-premium for '"
                    + username + '\'');
        }

        switch (decision) {
            case DENY -> {
                event.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                        messages.disconnect(genericPreLoginDeny(), "auth.preLogin.nameConflict",
                                Messages.ph("username", username))));
                intents.put(cacheKey, LoginIntent.rejected(routeLabel));
                return;
            }
            case RENAME -> {
                String signal = renameSignal(connection);
                String target = sourceGenerator.generate(username, signal);
                event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
                // A rewrite implies the client is presenting someone else's name - this
                // is always a "cracked-on-premium-name" intent from the protocol's view.
                LoginIntent intent = mojangOwnsName
                        ? LoginIntent.crackedOnPremiumName(associatedUuid, routeLabel, registered)
                        : LoginIntent.cracked(associatedUuid, routeLabel, registered);
                intents.put(cacheKey, intent.withPendingRename(username, target));
                pendingRenameKeyByConnection.put(connection, cacheKey);
                return;
            }
            case ALLOW -> {
                // Explicit allow: admit the name as-is. When Mojang owns it, honour
                // forceOnlineMode only if the route still enforces premium sessions
                // elsewhere - otherwise treat as cracked-on-premium-name.
                event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
                LoginIntent intent = mojangOwnsName
                        ? LoginIntent.crackedOnPremiumName(associatedUuid, routeLabel, registered)
                        : LoginIntent.cracked(associatedUuid, routeLabel, registered);
                intents.put(cacheKey, intent);
                return;
            }
            case NO_MATCH -> {
                // Fall through to the default branch below.
            }
        }

        if (mojangOwnsName) {
            // No rule matched a Mojang-owned name: treat the client as a premium
            // session so the real owner never has to share their name with cracked
            // impostors.
            event.setResult(PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
            intents.put(cacheKey, LoginIntent.premium(lookup.profile().get().uuid(), routeLabel));
            return;
        }

        event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
        intents.put(cacheKey, LoginIntent.cracked(associatedUuid, routeLabel, registered));
    }

    /**
     * Outcome of {@link #evaluateConflicts} shared with the caller. Kept distinct from
     * {@link AuthPolicy.ConflictAction} because {@code SKIP} only has meaning during
     * evaluation - callers only ever see a concrete decision or {@link #NO_MATCH}.
     */
    enum ConflictDecision { RENAME, DENY, ALLOW, NO_MATCH }

    /**
     * When {@code enforce-premium} is on and Mojang owns the submitted name, conflict
     * outcomes {@link ConflictDecision#RENAME} and {@link ConflictDecision#ALLOW} must
     * not force an offline session: the real owner is promoted to {@code forceOnlineMode}
     * via the {@link ConflictDecision#NO_MATCH} fall-through. {@link ConflictDecision#DENY}
     * is preserved so operators can still hard-block a name.
     */
    static ConflictDecision applyEnforcePremiumSupersession(ConflictDecision decision,
                                                            boolean mojangOwnsName,
                                                            boolean enforcePremium) {
        if (mojangOwnsName && enforcePremium
                && (decision == ConflictDecision.RENAME || decision == ConflictDecision.ALLOW)) {
            return ConflictDecision.NO_MATCH;
        }
        return decision;
    }

    /**
     * Evaluate the four rules in fixed order (most-specific → least-specific):
     * registered-cracked, premium-name-seen, any-name-seen, mojang-premium. The first
     * rule that both matches the facts <em>and</em> has a non-{@code SKIP} action
     * wins. If every rule skips or misses we return {@link ConflictDecision#NO_MATCH}
     * and the caller falls back to its default branch.
     */
    static ConflictDecision evaluateConflicts(AuthPolicy.UsernameConflictPolicy rules,
                                               Optional<Account> dbAccount,
                                               MojangLookup.Result mojang) {
        if (rules == null) return ConflictDecision.NO_MATCH;
        boolean mojangOwnsName = mojang != null && mojang.premium() && mojang.profile().isPresent();
        boolean dbHit = dbAccount.isPresent();
        // whenRegisteredCracked fires on any row that has a password hash, including a premium
        // row that was upgraded via /register (so the holder can fall back to cracked /login).
        boolean dbRegistered = dbAccount.map(Account::hasPassword).orElse(false);
        boolean dbPremium = dbAccount.map(Account::premium).orElse(false);

        if (dbRegistered) {
            ConflictDecision decision = toDecision(rules.whenRegisteredCracked());
            if (decision != null) return decision;
        }
        if (mojangOwnsName && dbPremium) {
            ConflictDecision decision = toDecision(rules.whenPremiumNameSeen());
            if (decision != null) return decision;
        }
        if (dbHit) {
            ConflictDecision decision = toDecision(rules.whenAnyNameSeen());
            if (decision != null) return decision;
        }
        if (mojangOwnsName) {
            ConflictDecision decision = toDecision(rules.whenMojangPremium());
            if (decision != null) return decision;
        }
        return ConflictDecision.NO_MATCH;
    }

    private static ConflictDecision toDecision(AuthPolicy.ConflictAction action) {
        if (action == null) return null;
        return switch (action) {
            case RENAME -> ConflictDecision.RENAME;
            case DENY -> ConflictDecision.DENY;
            case ALLOW -> ConflictDecision.ALLOW;
            case SKIP -> null;
        };
    }

    @Subscribe
    public void onGameProfileRequest(GameProfileRequestEvent event) {
        if (event.isOnlineMode()) {
            return; // Mojang-verified profile, leave it alone.
        }

        InboundConnection connection = event.getConnection();
        InetSocketAddress remote = connection.getRemoteAddress();
        String username = event.getUsername();
        String cacheKey = intentKey(remote, username);
        LoginIntent intent = intents.getIfPresent(cacheKey);
        if (intent == null || !intent.hasPendingRename()) {
            String linkedKey = pendingRenameKeyByConnection.getIfPresent(connection);
            if (linkedKey != null) {
                LoginIntent alt = intents.getIfPresent(linkedKey);
                if (alt != null && alt.hasPendingRename()) {
                    intent = alt;
                    cacheKey = linkedKey;
                }
            }
        }
        if (intent == null || !intent.hasPendingRename()) {
            return;
        }

        String renameFrom = intent.pendingRenameHandshakeUsername() != null
                && !intent.pendingRenameHandshakeUsername().isBlank()
                ? intent.pendingRenameHandshakeUsername()
                : username;

        String target = intent.pendingRenameTarget();
        GameProfile newProfile = GameProfile.forOfflinePlayer(target);
        event.setGameProfile(newProfile);
        
        // EaglercraftXServer intercepts the GameProfileRequestEvent after us (priority -16384)
        // and overrides the UUID with the one it parsed from the handshake. To prevent this from
        // reverting the rename's UUID, we proactively rewrite it in the pipeline data.
        eaglerIntegration.rewriteEaglerUUID(connection, newProfile.getId());

        intents.invalidate(cacheKey);
        pendingRenameKeyByConnection.invalidate(connection);

        intents.put(intentKey(remote, target),
                intent.withGamertagRename(renameFrom, target));

        repository.logAudit(AuditEvent.PROFILE_CONFLICT, null, renameFrom,
                remoteIp(remote), null,
                "rewritten_to=" + target);
        logger.info("Rewrote profile for offline client '" + renameFrom + "' to '" + target
                + "' (username-conflicts rule, anti-impersonation).");
    }

    /**
     * Upserts a row in accounts for a verified premium login. Called from AuthManager on PostLogin
     * when the player is Mojang-verified.
     */
    public Account registerPremium(UUID uuid, String username, String ip) {
        return accountService.upsertPremium(uuid, username, ip);
    }

    private static String intentKey(InetSocketAddress address, String username) {
        String ip = address == null ? "?" : address.getAddress().getHostAddress();
        return ip + "/" + username.toLowerCase(Locale.ROOT);
    }

    private static String remoteIp(InetSocketAddress address) {
        return address == null ? null : address.getAddress().getHostAddress();
    }

    private static String extractVirtualHost(InboundConnection connection) {
        try {
            return HostnameRouting.normalizeVirtualHost(connection.getVirtualHost());
        } catch (Exception exception) {
            return null;
        }
    }

    /**
     * Persistent per-client identity token.
	 * Prefers the Eagler HTTP cookie when present.  If not, falls back to a hashed IP subnet
     * HTTP cookie when present (stable across browser sessions). Falls back to a hashed IP
     * {@code /24} for IPv4, {@code /48} for IPv6.  Returns {@code null} when neither source yields anything.
     */
    String renameSignal(InboundConnection connection) {
        if (connection == null) return null;
        if (eaglerIntegration != null) {
            Optional<String> cookie = eaglerIntegration.getCookie(connection);
            if (cookie.isPresent()) return "eagler:" + cookie.get();
        }
        return ipSubnetSignal(connection.getRemoteAddress());
    }

    static String ipSubnetSignal(InetSocketAddress address) {
        if (address == null) return null;
        java.net.InetAddress inet = address.getAddress();
        if (inet == null) return null;
        byte[] raw = inet.getAddress();
        if (raw == null) return null;
        int prefixBytes;
        String tag;
        if (raw.length == 4) {
            prefixBytes = 3;        // /24
            tag = "ip4";
        } else if (raw.length == 16) {
            prefixBytes = 6;        // /48
            tag = "ip6";
        } else {
            return null;
        }
        StringBuilder hex = new StringBuilder(tag.length() + 1 + prefixBytes * 2);
        hex.append(tag).append(':');
        for (int i = 0; i < prefixBytes; i++) {
            hex.append(String.format("%02x", raw[i]));
        }
        return hex.toString();
    }

    public LoginIntent consumeIntent(InetSocketAddress address, String username) {
        String key = intentKey(address, username);
        LoginIntent intent = intents.getIfPresent(key);
        if (intent != null) {
            intents.invalidate(key);
        }
        return intent;
    }

    /**
     * Stashed decision for a single connection, keyed by remote address + username. Carries the
     * resolved route label so AuthManager can look up the policy at PostLogin, plus a
     * {@code registered} bit that selects between the cracked.registered and
     * cracked.unregistered {@link AuthPolicy.GateSpec} without a second DB round-trip.
     *
     * <p>For {@link Kind#PREMIUM}, {@link Kind#DISABLED} and {@link Kind#REJECTED} the
     * {@code registered} bit is irrelevant and set to {@code false}.
     */
    public record LoginIntent(
            Kind kind,
            UUID associatedUuid,
            String routeLabel,
            boolean registered,
            String gamertagRenamedFrom,
            String gamertagRenamedTo,
            /** Username from the PreLogin handshake; used when the profile stage reports a different string. */
            String pendingRenameHandshakeUsername,
            String pendingRenameTarget
    ) {
        public enum Kind {
            PREMIUM,
            /** Plain cracked: Mojang said not premium (or lookup disabled). */
            CRACKED,
            /** Cracked client presenting a Mojang-premium name where {@code enforce-premium=false}. */
            CRACKED_ON_PREMIUM_NAME,
            /** Cracked subsystem disabled on this route: no auth at all. */
            DISABLED,
            REJECTED
        }

        public static LoginIntent rejected(String routeLabel) {
            return new LoginIntent(Kind.REJECTED, null, routeLabel, false, null, null, null, null);
        }

        public static LoginIntent premium(UUID uuid, String routeLabel) {
            return new LoginIntent(Kind.PREMIUM, uuid, routeLabel, false, null, null, null, null);
        }

        public static LoginIntent cracked(UUID existingUuid, String routeLabel, boolean registered) {
            return new LoginIntent(Kind.CRACKED, existingUuid, routeLabel, registered, null, null, null, null);
        }

        public static LoginIntent crackedOnPremiumName(UUID existingUuid, String routeLabel, boolean registered) {
            return new LoginIntent(Kind.CRACKED_ON_PREMIUM_NAME, existingUuid, routeLabel, registered,
                    null, null, null, null);
        }

        public static LoginIntent disabled(String routeLabel) {
            return new LoginIntent(Kind.DISABLED, null, routeLabel, false, null, null, null, null);
        }

        /** Stash the original requested name when the profile is rewritten to a generated gamertag. */
        public LoginIntent withGamertagRename(String fromUsername, String assignedGamertag) {
            return new LoginIntent(kind, associatedUuid, routeLabel, registered,
                    fromUsername, assignedGamertag, null, null);
        }

        /**
         * Stamp a pre-computed rename target. {@code onGameProfileRequest} honours this
         * without re-consulting Mojang. The pending target is cleared once the rewrite
         * is applied (via {@link #withGamertagRename(String, String)}).
         *
         * @param handshakeUsername username from {@link PreLoginEvent} (authoritative for audit / intent keys)
         */
        public LoginIntent withPendingRename(String handshakeUsername, String target) {
            return new LoginIntent(kind, associatedUuid, routeLabel, registered,
                    gamertagRenamedFrom, gamertagRenamedTo, handshakeUsername, target);
        }

        public boolean hasGamertagRename() {
            return gamertagRenamedFrom != null && gamertagRenamedTo != null;
        }

        public boolean hasPendingRename() {
            return pendingRenameTarget != null && !pendingRenameTarget.isBlank();
        }

        public boolean rejected() { return kind == Kind.REJECTED; }
        public boolean premium() { return kind == Kind.PREMIUM; }
        public boolean cracked() { return kind == Kind.CRACKED || kind == Kind.CRACKED_ON_PREMIUM_NAME; }
        public boolean disabled() { return kind == Kind.DISABLED; }
    }
}
