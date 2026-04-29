package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AuthManager;
import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.Optional;
import java.util.UUID;

/**
 * Shared plumbing for the auth commands: {@link AuthManager}, limbo server, and {@link Messages}.
 */
public final class AuthCommandContext {
    private final AuthManager authManager;
    private final RegisteredServer limboServer;
    private volatile Messages messages;

    public AuthCommandContext(AuthManager authManager, RegisteredServer limboServer, Messages messages) {
        this.authManager = authManager;
        this.limboServer = limboServer;
        this.messages = messages;
    }

    public AuthManager authManager() {
        return authManager;
    }

    public RegisteredServer limboServer() {
        return limboServer;
    }

    public Messages messages() {
        return messages;
    }

    public void setMessages(Messages messages) {
        this.messages = messages;
    }

    public void sendKey(CommandSource source, String dottedKey, TagResolver... resolvers) {
        messages.send(source, dottedKey, resolvers);
    }

    public boolean isOnLimbo(Player player) {
        if (limboServer == null) return false;
        return player.getCurrentServer()
                .map(server -> server.getServerInfo().getName().equals(limboServer.getServerInfo().getName()))
                .orElse(false);
    }

    public AuthPolicy policyFor(Player player) {
        return authManager.getPolicyForPlayer(player);
    }

    public AuthManager.AuthState stateFor(Player player) {
        return authManager.getAuthState(player);
    }

    /**
     * When non-empty, {@link LoginCommand} should send the returned messages.yml key and return
     * without processing credentials. Separates gate-released sessions ({@code required=false})
     * from mandatory login ({@code required=true}).
     */
    public Optional<String> loginEarlyExitKey(Player player) {
        UUID uuid = player.getUniqueId();
        var session = authManager.getSessionManager();
        if (!session.isAuthenticated(uuid)) {
            return Optional.empty();
        }
        if (session.isAwaitingTotp(uuid)) {
            return Optional.of("auth.login.finishTotpFirst");
        }
        AuthPolicy policy = policyFor(player);
        if (policy.requiredFor(stateFor(player).registered())) {
            return Optional.of("auth.login.alreadyLoggedIn");
        }
        return Optional.empty();
    }

    /**
     * @return {@code null} if registration-related commands may run; otherwise the messages.yml key
     *         to send via {@link #sendKey(CommandSource, String, TagResolver...)}.
     */
    public String registrationDeniedKey(Player player) {
        AuthPolicy policy = policyFor(player);
        if (policy.isPremiumOnly()) {
            return "auth.gate.premiumOnly";
        }
        if (policy.isCrackedDisabled()) {
            return "auth.gate.disabledRegister";
        }

        AuthManager.AuthState state = stateFor(player);
        AuthPolicy.GateLocation gate = policy.gateFor(state.registered());
        if (gate == AuthPolicy.GateLocation.LIMBO && !isOnLimbo(player)) {
            return "auth.gate.limboOnly";
        }
        return null;
    }

    /**
     * @return {@code null} if account-management commands may run; otherwise a messages.yml key.
     */
    public String accountManagementDeniedKey(Player player) {
        AuthPolicy policy = policyFor(player);
        if (policy.isPremiumOnly()) {
            return "auth.gate.premiumOnly";
        }
        if (policy.isCrackedDisabled()) {
            return "auth.gate.disabledManage";
        }

        AuthManager.AuthState state = stateFor(player);
        AuthPolicy.GateLocation gate = policy.gateFor(state.registered());
        if (gate == AuthPolicy.GateLocation.LIMBO && !isOnLimbo(player)) {
            if (authManager.isAwaitingRememberChoice(player.getUniqueId())) {
                return null;
            }
            return "auth.gate.managementLimboOnly";
        }
        return null;
    }
}
