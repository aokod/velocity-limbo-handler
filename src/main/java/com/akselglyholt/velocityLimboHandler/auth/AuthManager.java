package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.misc.ReconnectBlocker;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.akselglyholt.velocityLimboHandler.storage.model.TrustedSession;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Facade that coordinates the whole authentication subsystem:
 * <ul>
 *     <li>{@link PreLoginGate} registers for Velocity's pre-login / profile events.</li>
 *     <li>{@link PostLoginEvent} handlers mark players authenticated (premium / trusted)
 *         or start an unauth timer.</li>
 *     <li>Exposes helpers the command classes need (login, register, etc.).</li>
 * </ul>
 *
 * <p>The resolved {@link AuthRoute} label is stashed on the player's {@link AuthState}
 * at PostLogin so downstream components ({@link #getPolicyForPlayer(Player)},
 * ConnectionListener, auth commands) can reason about the policy for the whole session.
 *
 * <p>{@code isAuthBlocked} is retained so the existing ReconnectHandler keeps gating
 * queue reconnects on authentication.
 */
public final class AuthManager implements AutoCloseable {
    public enum AuthKind { PREMIUM, CRACKED, DISABLED, UNKNOWN }

    /**
     * Per-player snapshot taken at PostLogin and kept for the duration of the session.
     *
     * @param registered true iff the player already has a non-premium account row on this proxy;
     *                   selects which {@link AuthPolicy.GateSpec} applies for this session
     */
    public record AuthState(AuthKind kind, String routeLabel, boolean registered) {
        public static final AuthState UNKNOWN = new AuthState(AuthKind.UNKNOWN, null, false);
    }

    private final Object plugin;
    private final ProxyServer proxy;
    private final ReconnectBlocker blocker;
    private final AccountService accountService;
    private final SessionManager sessionManager;
    private final PreLoginGate preLoginGate;
    private final TotpService totpService;
    private final GamertagGenerator gamertagGenerator;
    private final EaglerIntegration eagler;
    private final AuthRouteTable routeTable;
    private final Logger logger;
    private volatile Messages messages;
    private volatile long joinMessageDelayMs;
    private final Map<UUID, AuthState> authStates = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> timeouts = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> joinWelcomeTasks = new ConcurrentHashMap<>();
    // Staged at PostLogin, consumed on first ServerPostConnectEvent so chat is sent after the
    // client has transitioned CONFIGURATION -> PLAY on a backend. Avoids the ViaVersion/config-phase
    // race where chat sent from a PostLogin-rooted scheduler is decoded against the wrong packet
    // table (or dropped) before the client enters PLAY state.
    private final Map<UUID, Runnable> pendingJoinChat = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> rememberPrompted = new ConcurrentHashMap<>();
    private Consumer<Player> postAuthHook;

    public AuthManager(Object plugin,
                       ProxyServer proxy,
                       ReconnectBlocker blocker,
                       AccountService accountService,
                       SessionManager sessionManager,
                       PreLoginGate preLoginGate,
                       TotpService totpService,
                       GamertagGenerator gamertagGenerator,
                       EaglerIntegration eagler,
                       AuthRouteTable routeTable,
                       long joinMessageDelayMs,
                       Messages messages,
                       Logger logger) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.blocker = blocker;
        this.accountService = accountService;
        this.sessionManager = sessionManager;
        this.preLoginGate = preLoginGate;
        this.totpService = totpService;
        this.gamertagGenerator = gamertagGenerator;
        this.eagler = eagler;
        this.routeTable = routeTable;
        this.joinMessageDelayMs = joinMessageDelayMs;
        this.messages = messages;
        this.logger = logger;

        EventManager events = proxy.getEventManager();
        events.register(plugin, preLoginGate);
        events.register(plugin, PostLoginEvent.class, this::onPlayerJoin);
        events.register(plugin, DisconnectEvent.class, this::onPlayerLeave);
    }

    public void setPostAuthHook(Consumer<Player> hook) {
        this.postAuthHook = hook;
    }

    public void setMessages(Messages messages) {
        this.messages = messages;
    }

    public void setJoinMessageDelayMs(long joinMessageDelayMs) {
        this.joinMessageDelayMs = Math.max(0L, joinMessageDelayMs);
    }

    public boolean isAuthBlocked(Player player) {
        if (player == null) return true;
        return !sessionManager.isAuthenticated(player.getUniqueId());
    }

    public AuthKind getAuthKind(UUID uuid) {
        return authStates.getOrDefault(uuid, AuthState.UNKNOWN).kind();
    }

    public AuthState getAuthState(UUID uuid) {
        return authStates.getOrDefault(uuid, AuthState.UNKNOWN);
    }

    /** Convenience: look up the per-session state by {@link Player}. */
    public AuthState getAuthState(Player player) {
        if (player == null) return AuthState.UNKNOWN;
        return getAuthState(player.getUniqueId());
    }

    /**
     * Resolve the auth policy for a live player. Returns the default policy if the
     * player has no recorded state yet (e.g. before PostLogin) or has already disconnected.
     */
    public AuthPolicy getPolicyForPlayer(Player player) {
        if (player == null) return routeTable.defaultPolicy();
        AuthState state = authStates.get(player.getUniqueId());
        if (state == null) return routeTable.defaultPolicy();
        return routeTable.resolveByLabel(state.routeLabel()).policy();
    }

    public AuthRoute getRouteForPlayer(Player player) {
        if (player == null) return routeTable.defaultRoute();
        AuthState state = authStates.get(player.getUniqueId());
        if (state == null) return routeTable.defaultRoute();
        return routeTable.resolveByLabel(state.routeLabel());
    }

    public AuthRouteTable getRouteTable() { return routeTable; }
    public AccountService getAccountService() { return accountService; }
    public SessionManager getSessionManager() { return sessionManager; }
    public TotpService getTotpService() { return totpService; }
    public GamertagGenerator getGamertagGenerator() { return gamertagGenerator; }
    public EaglerIntegration getEagler() { return eagler; }

    // ---------------------------------------------------------------------- Join handling

    private void onPlayerJoin(PostLoginEvent event) {
        Player player = event.getPlayer();
        String ip = ip(player);
        String username = player.getUsername();
        UUID uuid = player.getUniqueId();

        PreLoginGate.LoginIntent intent = preLoginGate.consumeIntent(player.getRemoteAddress(), username);
        if (intent != null && intent.hasPendingRename()) {
            logger.warning("Gamertag rename still pending at PostLogin for '" + username
                    + "'; GameProfileRequest did not apply the rewrite. Disconnecting.");
            player.disconnect(messages.disconnect(
                    Component.text("Could not finalize your connection. Please try again."),
                    "auth.preLogin.profileRewriteFailed"));
            return;
        }

        String routeLabel = intent == null ? AuthRouteTable.DEFAULT_LABEL : intent.routeLabel();
        AuthPolicy policy = routeTable.resolveByLabel(routeLabel).policy();

        AuthKind kind = classify(intent, policy);
        boolean registered = intent != null && intent.registered();
        authStates.put(uuid, new AuthState(kind, routeLabel, registered));

        Consumer<Player> deferredAuthChat;
        if (kind == AuthKind.DISABLED) {
            // No account upsert, no blocker, no timer. Just mark the session as "good"
            // so commands and the limbo reroute treat the player as fully through.
            sessionManager.markAuthenticated(uuid);
            blocker.unblock(uuid);
            if (postAuthHook != null) {
                postAuthHook.accept(player);
            }
            deferredAuthChat = p -> { };
        } else if (kind == AuthKind.PREMIUM) {
            deferredAuthChat = handlePremiumJoin(player, uuid, username, ip, policy);
        } else {
            deferredAuthChat = handleCrackedJoin(player, uuid, username, ip, policy, registered);
        }

        // Stage the chat Runnable — do NOT schedule it against wall-clock from PostLogin. The
        // ConnectionListener will consume it on the first ServerPostConnectEvent, which is the
        // earliest moment the client is guaranteed to have received a backend JoinGame packet.
        pendingJoinChat.put(uuid, () -> {
            sendJoinGreetings(player, intent, kind, routeLabel, policy);
            deferredAuthChat.accept(player);
        });
    }

    /**
     * Called from {@link com.akselglyholt.velocityLimboHandler.listeners.ConnectionListener}
     * on the first {@code ServerPostConnectEvent} for this session (previousServer == null).
     * Runs the staged greeting/auth-prompt Runnable through the existing short delay so the
     * client has a moment to finish {@code CONFIGURATION -> PLAY} (and ViaVersion has a moment
     * to finish translating that transition for cross-version clients).
     */
    public void fireJoinChatOnBackendArrival(Player player) {
        if (player == null) return;
        Runnable action = pendingJoinChat.remove(player.getUniqueId());
        if (action == null) return;
        runJoinWelcome(player, action);
    }

    private AuthKind classify(PreLoginGate.LoginIntent intent, AuthPolicy policy) {
        if (intent == null) {
            return policy.isCrackedDisabled() ? AuthKind.DISABLED : AuthKind.CRACKED;
        }
        if (intent.disabled()) return AuthKind.DISABLED;
        if (intent.premium()) return AuthKind.PREMIUM;
        if (intent.cracked()) return AuthKind.CRACKED;
        return AuthKind.UNKNOWN;
    }

    /** Join side effects immediately; deferred auth chat is returned for the single join-message task. */
    private Consumer<Player> handlePremiumJoin(Player player, UUID uuid, String username, String ip, AuthPolicy policy) {
        if (policy.allowPremiumTakeover()) {
            Optional<Account> existing = accountService.findByUsername(username);
            if (existing.isPresent() && !existing.get().premium()
                    && !existing.get().uuid().equals(uuid)) {
                UUID priorUuid = existing.get().uuid();
                Account taken = accountService.transferToPremium(priorUuid, uuid, username, ip);
                accountService.recordLoginSuccess(uuid, ip, taken.lastServer());
                logger.info("Premium takeover: Mojang owner " + uuid + " reclaimed '" + username
                        + "' from cracked UUID " + priorUuid);
                markAuthenticated(player, false);
                return p -> messages.send(p, "auth.session.premiumTakeoverNotice", Messages.ph("username", username));
            }
        }

        Account account = preLoginGate.registerPremium(uuid, username, ip);
        accountService.recordLoginSuccess(uuid, ip, account.lastServer());
        markAuthenticated(player, false);
        return p -> { };
    }

    private Consumer<Player> handleCrackedJoin(Player player, UUID uuid, String username, String ip,
                                                 AuthPolicy policy, boolean registered) {
        Optional<Account> accountOpt = accountService.findByUuid(uuid)
                .or(() -> accountService.findByUsername(username));
        boolean hasCrackedAccount = accountOpt.isPresent() && !accountOpt.get().premium();

        // Registered players with a valid trusted session always skip the gate, regardless of
        // whether auth is required on this route - that's the whole point of "remember me".
        if (hasCrackedAccount) {
            Account account = accountOpt.get();
            String cookie = eagler.isAvailable() ? eagler.getCookie(player).orElse(null) : null;
            Optional<TrustedSession> trusted = sessionManager.findTrustedSession(
                    account.uuid(), ip,
                    policy.session().useEaglerCookie() ? cookie : null,
                    policy.session());
            if (trusted.isPresent()) {
                accountService.recordLoginSuccess(account.uuid(), ip, account.lastServer());
                markAuthenticated(player, false);
                String trustedName = account.username();
                return p -> messages.send(p, "auth.session.trustedWelcome", Messages.ph("username", trustedName));
            }
        }

        // `registered` was captured at PreLogin from the DB; prefer it, but fall back to the
        // current lookup in case the row was just created by another connection.
        boolean effectivelyRegistered = registered || hasCrackedAccount;
        boolean required = policy.requiredFor(effectivelyRegistered);

        if (!required) {
            // required=false on this side: let the player through immediately. Commands stay
            // open; /register and /login remain voluntary.
            markAuthenticated(player, false);
            if (hasCrackedAccount) {
                String loginName = accountOpt.get().username();
                return p -> messages.send(p, "auth.prompt.optionalLogin", Messages.ph("username", loginName));
            }
            return p -> messages.send(p, "auth.prompt.optionalRegister", Messages.ph("username", username));
        }

        blocker.block(uuid, "auth");
        long timeoutSeconds = policy.limits().unauthKickTimeout().toSeconds();
        int timeoutInt = (int) timeoutSeconds;
        if (hasCrackedAccount) {
            boolean totpAfter = accountOpt.get().hasTotp();
            scheduleTimeout(player, policy.limits().unauthKickTimeout());
            return p -> {
                messages.send(p, "auth.prompt.login",
                        Messages.ph("username", p.getUsername()),
                        Messages.ph("timeout_seconds", timeoutInt));
                if (totpAfter) {
                    messages.send(p, "auth.prompt.totpAfterPassword");
                }
            };
        }
        scheduleTimeout(player, policy.limits().unauthKickTimeout());
        return p -> {
            messages.send(p, "auth.prompt.register", Messages.ph("timeout_seconds", timeoutInt));
            messages.send(p, "auth.prompt.registerReminder", Messages.ph("username", username));
        };
    }

    private void onPlayerLeave(DisconnectEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        cancelJoinWelcomeTask(uuid);
        pendingJoinChat.remove(uuid);
        cancelTimeout(uuid);
        sessionManager.clear(uuid);
        authStates.remove(uuid);
        rememberPrompted.remove(uuid);
    }

    static boolean disconnectOwnsSession(Player disconnecting, Player active) {
        return active == null || active == disconnecting;
    }

    // ---------------------------------------------------------------------- State transitions

    public void markAuthenticated(Player player, boolean promptRememberMe) {
        UUID uuid = player.getUniqueId();
        AuthPolicy policy = getPolicyForPlayer(player);
        sessionManager.markAuthenticated(uuid);
        blocker.unblock(uuid);
        cancelTimeout(uuid);
        if (promptRememberMe && policy.session().promptRememberMe() && policy.session().enabled()) {
            rememberPrompted.put(uuid, Boolean.TRUE);
            messages.send(player, "auth.prompt.rememberDevice");
        }
        if (postAuthHook != null) {
            postAuthHook.accept(player);
        }
    }

    public boolean isAwaitingRememberChoice(UUID uuid) {
        return rememberPrompted.containsKey(uuid);
    }

    public void consumeRememberChoice(Player player, boolean remember) {
        UUID uuid = player.getUniqueId();
        if (rememberPrompted.remove(uuid) == null) return;
        if (!remember) return;
        AuthPolicy policy = getPolicyForPlayer(player);
        if (!policy.session().enabled()) return;
        String ip = ip(player);
        String cookie = (policy.session().useEaglerCookie() && eagler.isAvailable())
                ? eagler.getCookie(player).orElse(null) : null;
        sessionManager.trust(uuid, ip, cookie, policy.session());
    }

    public void forceLogout(Player player) {
        UUID uuid = player.getUniqueId();
        sessionManager.clear(uuid);
        sessionManager.forgetAllTrusts(uuid);
        blocker.block(uuid, "auth");
        accountService.recordLogout(uuid, ip(player));
    }

    // ---------------------------------------------------------------------- Helpers

    private void scheduleTimeout(Player player, Duration timeout) {
        UUID uuid = player.getUniqueId();
        cancelTimeout(uuid);
        long timeoutMs = timeout == null ? 0 : timeout.toMillis();
        if (timeoutMs <= 0) return;
        ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> {
            if (player.isActive() && !sessionManager.isAuthenticated(uuid)) {
                Component fallback = messages.parseResolved("&cYou took too long to authenticate. Please reconnect and try again.");
                player.disconnect(messages.disconnect(fallback, "auth.session.unauthTimeoutKick"));
            }
            timeouts.remove(uuid);
        }).delay(timeoutMs, TimeUnit.MILLISECONDS).schedule();
        timeouts.put(uuid, task);
    }

    private void cancelTimeout(UUID uuid) {
        ScheduledTask existing = timeouts.remove(uuid);
        if (existing != null) existing.cancel();
    }

    private void runJoinWelcome(Player player, Runnable action) {
        UUID uuid = player.getUniqueId();
        if (joinMessageDelayMs <= 0) {
            if (player.isActive()) {
                action.run();
            }
            return;
        }
        cancelJoinWelcomeTask(uuid);
        ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> {
            try {
                if (player.isActive()) {
                    action.run();
                }
            } finally {
                joinWelcomeTasks.remove(uuid);
            }
        }).delay(joinMessageDelayMs, TimeUnit.MILLISECONDS).schedule();
        joinWelcomeTasks.put(uuid, task);
    }

    private void cancelJoinWelcomeTask(UUID uuid) {
        ScheduledTask existing = joinWelcomeTasks.remove(uuid);
        if (existing != null) {
            existing.cancel();
        }
    }

    private static String ip(Player player) {
        InetSocketAddress addr = player.getRemoteAddress();
        return addr == null ? null : addr.getAddress().getHostAddress();
    }

    private void sendJoinGreetings(Player player, PreLoginGate.LoginIntent intent, AuthKind kind, String routeLabel,
                                   AuthPolicy policy) {
        boolean registeredSide = intent != null && intent.registered();
        AuthPolicy.GateLocation gate = policy.gateFor(registeredSide);
        TagResolver base = TagResolver.resolver(
                Messages.ph("username", player.getUsername()),
                Messages.ph("player", player.getUsername()),
                Messages.ph("route", routeLabel == null ? "" : routeLabel),
                Messages.ph("gate", gate.configKey()));
        if (intent != null && intent.hasGamertagRename()) {
            messages.send(player, "auth.preLogin.gamertagAssigned",
                    Messages.ph("username", intent.gamertagRenamedFrom()),
                    Messages.ph("gamertag", intent.gamertagRenamedTo()));
        }
        switch (kind) {
            case PREMIUM -> messages.send(player, "join.greeting.premium", base);
            case DISABLED -> messages.send(player, "join.greeting.disabledRoute", base);
            case CRACKED -> {
                if (intent != null && intent.kind() == PreLoginGate.LoginIntent.Kind.CRACKED_ON_PREMIUM_NAME) {
                    sendJoinGreetingPreferGate(player, "join.greeting.crackedOnPremiumName", gate, base);
                } else if (intent != null && intent.registered()) {
                    sendJoinGreetingPreferGate(player, "join.greeting.crackedRegistered", gate, base);
                } else {
                    sendJoinGreetingPreferGate(player, "join.greeting.crackedUnregistered", gate, base);
                }
            }
            default -> { }
        }
    }

    /**
     * Sends {@code <baseKey>Limbo} or {@code <baseKey>Backend} when set; otherwise falls back to {@code baseKey}
     * so existing single-line configs keep working.
     */
    private void sendJoinGreetingPreferGate(Player player, String baseKey, AuthPolicy.GateLocation gate,
                                            TagResolver base) {
        String gatedKey = baseKey + (gate == AuthPolicy.GateLocation.LIMBO ? "Limbo" : "Backend");
        if (!messages.isSilent(gatedKey)) {
            messages.send(player, gatedKey, base);
        } else if (!messages.isSilent(baseKey)) {
            messages.send(player, baseKey, base);
        }
    }

    @Override
    public void close() {
        joinWelcomeTasks.values().forEach(ScheduledTask::cancel);
        joinWelcomeTasks.clear();
        pendingJoinChat.clear();
        timeouts.values().forEach(ScheduledTask::cancel);
        timeouts.clear();
        authStates.clear();
        rememberPrompted.clear();
    }

    /** Default unauth timeout from the default route, used by older call sites that
     *  don't (yet) know the player's policy. */
    public Duration getUnauthTimeout() {
        return routeTable.defaultPolicy().limits().unauthKickTimeout();
    }
}
