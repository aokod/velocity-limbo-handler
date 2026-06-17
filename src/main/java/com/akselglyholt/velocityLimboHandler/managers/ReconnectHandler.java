package com.akselglyholt.velocityLimboHandler.managers;

import com.akselglyholt.velocityLimboHandler.auth.AuthManager;
import com.akselglyholt.velocityLimboHandler.config.ConfigManager;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.misc.MessageFormatter;
import com.akselglyholt.velocityLimboHandler.misc.Utility;
import com.akselglyholt.velocityLimboHandler.storage.PlayerManager;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Optional;
import java.util.logging.Logger;

public class ReconnectHandler {
    private final PlayerManager playerManager;
    private final AuthManager authManager;
    private final ConfigManager configManager;
    private final Logger logger;

    public ReconnectHandler(PlayerManager playerManager, AuthManager authManager, ConfigManager configManager, Logger logger) {
        this.playerManager = playerManager;
        this.authManager = authManager;
        this.configManager = configManager;
        this.logger = logger;
    }

    public boolean reconnectPlayer(Player player) {
        if (player == null || !player.isActive()) return false;
        if (authManager.isAuthBlocked(player)) return false;

        RegisteredServer previousServer = playerManager.getPreviousServer(player);
        if (previousServer == null) return false;

        if (playerManager.isPlayerConnecting(player)) return false;

        if (playerManager.isInReconnectBackoff(player, System.currentTimeMillis())) return false;

        playerManager.setPlayerConnecting(player, true);

        Messages messages = configManager.getMessages();

        // If enabled, check if a server responds to pings before connecting, asynchronously
        previousServer.ping().whenComplete((ping, throwable) -> {
            if (throwable != null || ping == null) {
                playerManager.setPlayerConnecting(player, false);
                return; // Server offline
            }

            // Check if the server is full
            if (ping.getPlayers().isEmpty()) {
                playerManager.setPlayerConnecting(player, false);
                return;
            }

            ServerPing.Players serverPlayers = ping.getPlayers().get();
            int maxPlayers = serverPlayers.getMax();
            int onlinePlayers = serverPlayers.getOnline();

            if (maxPlayers <= onlinePlayers) {
                playerManager.setPlayerConnecting(player, false);
                return;
            }

            // Check if maintenance mode is enabled on Backend Server
            if (Utility.isServerInMaintenance(previousServer.getServerInfo().getName())) {
                if (player.hasPermission("maintenance.admin")
                        || player.hasPermission("maintenance.bypass")
                        || player.hasPermission("maintenance.singleserver.bypass." + previousServer.getServerInfo().getName())
                        || Utility.playerMaintenanceWhitelisted(player)) {
                    logger.info("[Maintenance Bypass] " + player.getUsername() + " bypassed queue to join " + previousServer.getServerInfo().getName());
                } else {
                    playerManager.setPlayerConnecting(player, false);
                    return;
                }
            }

            Utility.logInformational(String.format("Connecting %s to %s", player.getUsername(), previousServer.getServerInfo().getName()));

            player.createConnectionRequest(previousServer).connect().whenComplete(((result, connectionThrowable) -> {
                playerManager.setPlayerConnecting(player, false);

                if (!player.isActive()) return;

                if (result.isSuccessful()) {
                    Utility.logInformational(String.format("Successfully reconnected %s to %s", player.getUsername(), previousServer.getServerInfo().getName()));
                    playerManager.removePlayerIssue(player);
                    playerManager.clearReconnectBackoff(player);
                    return;
                }

                if (result.getStatus() == ConnectionRequestBuilder.Status.CONNECTION_IN_PROGRESS) return;

                Utility.logInformational(String.format("Connection failed for %s to %s. Result status: %s",
                        player.getUsername(),
                        previousServer.getServerInfo().getName(),
                        result.getStatus()));

                if (connectionThrowable != null) {
                    String errorMessage = connectionThrowable.getMessage();
                    if (errorMessage == null) errorMessage = "";

                    String reasonFromComponent = "";
                    if (result.getReasonComponent().isPresent()) {
                        reasonFromComponent = PlainTextComponentSerializer.plainText().serialize(result.getReasonComponent().get());
                    }

                    String combinedErrorMessage = (errorMessage + " " + reasonFromComponent).toLowerCase();

                    if (playerConnectIssue(player, combinedErrorMessage, messages)) return;

                    recordBackoff(player);

                    String detail = errorMessage.isEmpty() ? reasonFromComponent : errorMessage;
                    Component fallback = messages.parseResolved("&cFailed to connect.");
                    player.sendMessage(messages.disconnect(fallback, "queue.connectFailedKick",
                            Messages.ph("reason", detail)));
                } else {
                    Optional<Component> reasonComponent = result.getReasonComponent();

                    if (reasonComponent.isPresent()) {
                        String reason = PlainTextComponentSerializer.plainText().serialize(reasonComponent.get()).toLowerCase();

                        if (playerConnectIssue(player, reason, messages)) return;

                        recordBackoff(player);

                        Component fallback = messages.parseResolved("&cFailed to connect.");
                        player.sendMessage(messages.disconnect(fallback, "queue.connectFailedKick",
                                Messages.ph("reason", reason)));
                    } else {
                        recordBackoff(player);
                    }
                }
            }));
        });

        return true;
    }

    private void recordBackoff(Player player) {
        playerManager.recordReconnectFailure(player,
                System.currentTimeMillis(),
                configManager.getReconnectBackoffInitialMs(),
                configManager.getReconnectBackoffMaxMs(),
                configManager.getReconnectBackoffMultiplier());
    }

    private boolean playerConnectIssue(Player player, String reason, Messages messages) {
        if (reason.contains("ban") || reason.contains("banned")) {
            String formattedMsg = MessageFormatter.formatMessage(configManager.getBannedMsg(), player);
            player.sendMessage(MessageFormatter.formatToComponent(formattedMsg, player, null));

            playerManager.addPlayerWithIssue(player, "banned");
            playerManager.removePlayerFromQueue(player);
            return true;
        }

        if (reason.contains("whitelist") || reason.contains("not whitelisted")) {
            String formattedMsg = MessageFormatter.formatMessage(configManager.getWhitelistedMsg(), player);
            player.sendMessage(MessageFormatter.formatToComponent(formattedMsg, player, null));

            playerManager.addPlayerWithIssue(player, "not_whitelisted");
            playerManager.removePlayerFromQueue(player);
            return true;
        }

        return false;
    }
}
