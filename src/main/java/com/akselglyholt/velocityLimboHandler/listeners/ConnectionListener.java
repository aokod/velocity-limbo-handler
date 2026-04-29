package com.akselglyholt.velocityLimboHandler.listeners;

import com.akselglyholt.velocityLimboHandler.VelocityLimboHandler;
import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.auth.AuthManager;
import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.managers.HostnameRouting;
import com.akselglyholt.velocityLimboHandler.managers.RouteResolver;
import com.akselglyholt.velocityLimboHandler.misc.Utility;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.NotNull;

public class ConnectionListener {

    @Subscribe
    public void onPlayerPreConnect(@NotNull ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        RegisteredServer intendedServer = event.getOriginalServer();
        RegisteredServer limbo = VelocityLimboHandler.getLimboServer();

        if (limbo == null) return;

        // Don't reroute if they are already going to Limbo.
        if (Utility.doServerNamesMatch(intendedServer, limbo)) {
            return;
        }

        AuthManager authManager = VelocityLimboHandler.getAuthManager();
        if (authManager != null && authManager.isAuthBlocked(player)) {
            AuthPolicy policy = authManager.getPolicyForPlayer(player);
            AuthManager.AuthState state = authManager.getAuthState(player);
            // Reroute to limbo only when this side of the gate is configured for LIMBO.
            // For BACKEND-gated routes the player lands on their target server and is still
            // command-gated by CommandExecuteEventListener until /login or /register completes.
            // required=false paths never leave the player blocked (AuthManager marks them
            // authenticated at PostLogin) so this branch simply won't fire for them.
            if (policy.requiredFor(state.registered())
                    && policy.gateFor(state.registered()) == AuthPolicy.GateLocation.LIMBO) {
                event.setResult(ServerPreConnectEvent.ServerResult.allowed(limbo));
                return;
            }
        }

        // If the plugin is the one moving the player, let them pass.
        if (VelocityLimboHandler.getPlayerManager().isPlayerConnecting(player)) {
            return;
        }

        if (VelocityLimboHandler.getPlayerManager().hasQueuedPlayers(intendedServer)) {
            event.setResult(ServerPreConnectEvent.ServerResult.allowed(limbo));
            VelocityLimboHandler.getLogger().info(String.format("Rerouting %s to Limbo (Server %s is queued)",
                    player.getUsername(), intendedServer.getServerInfo().getName()));
        }
    }

    @Subscribe
    public void onPlayerPostConnect(@NotNull ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        RegisteredServer limbo = VelocityLimboHandler.getLimboServer();
        RegisteredServer currentServer = player.getCurrentServer().map(ServerConnection::getServer).orElse(null);
        RegisteredServer previousServer = event.getPreviousServer();

        if (currentServer == null) {
            VelocityLimboHandler.getLogger().severe(String.format("Current server was null for %s.", player.getUsername()));
            return;
        }

        // First backend arrival for this session: fire the staged join-time chat now that the
        // client has received JoinGame. Sending from PostLoginEvent (even with a wall-clock delay)
        // races the client's CONFIGURATION -> PLAY transition and is dropped with ViaVersion in
        // the mix — see the map staged in AuthManager#onPlayerJoin.
        if (previousServer == null) {
            AuthManager authManager = VelocityLimboHandler.getAuthManager();
            if (authManager != null) {
                authManager.fireJoinChatOnBackendArrival(player);
            }
        }

        // Persist the last backend server for authenticated players so reconnects survive restarts.
        if (limbo != null && !Utility.doServerNamesMatch(currentServer, limbo)) {
            AccountService accountService = VelocityLimboHandler.getAccountService();
            if (accountService != null) {
                try {
                    accountService.recordLastServer(player.getUniqueId(), currentServer.getServerInfo().getName());
                } catch (Exception exception) {
                    VelocityLimboHandler.getLogger().fine("Failed to persist last_server for "
                            + player.getUsername() + ": " + exception.getMessage());
                }
            }
        }

        if (limbo != null && previousServer != null && Utility.doServerNamesMatch(previousServer, limbo)) {
            VelocityLimboHandler.getPlayerManager().removePlayer(player);
            return;
        }

        if (limbo != null && Utility.doServerNamesMatch(currentServer, limbo)) {
            RouteResolver resolver = VelocityLimboHandler.getRouteResolver();
            RegisteredServer intendedTarget = resolver != null
                    ? resolver.resolve(player, previousServer)
                    : (previousServer != null ? previousServer : VelocityLimboHandler.getDirectConnectServer());

            if (intendedTarget == null) {
                intendedTarget = VelocityLimboHandler.getDirectConnectServer();
            }

            String vh = HostnameRouting.normalizeVirtualHost(player.getVirtualHost());
            String prevName = previousServer != null ? previousServer.getServerInfo().getName() : "(none)";
            VelocityLimboHandler.getLogger().info(String.format(
                    "[routing] limbo-postconnect user=%s vhost=%s previous=%s queueTarget=%s",
                    player.getUsername(),
                    vh == null ? "(none)" : vh,
                    prevName,
                    intendedTarget.getServerInfo().getName()));

            VelocityLimboHandler.getPlayerManager().addPlayer(player, intendedTarget);
        }
    }

    @Subscribe
    public void onKickedFromServer(@NotNull KickedFromServerEvent event) {
        Player player = event.getPlayer();
        RegisteredServer limbo = VelocityLimboHandler.getLimboServer();
        if (limbo == null) return;

        RegisteredServer kickedFrom = event.getServer();
        if (Utility.doServerNamesMatch(kickedFrom, limbo)) return;

        Component reason = event.getServerKickReason()
                .orElse(Component.text("Disconnected from " + kickedFrom.getServerInfo().getName()));

        event.setResult(KickedFromServerEvent.RedirectPlayer.create(limbo, reason));
    }

    @Subscribe
    public void onDisconnect(@NotNull DisconnectEvent event) {
        Player player = event.getPlayer();
        VelocityLimboHandler.getPlayerManager().removePlayer(player);
        VelocityLimboHandler.getPlayerManager().removePlayerIssue(player);
        VelocityLimboHandler.getReconnectBlocker().unblock(player.getUniqueId());
    }
}
