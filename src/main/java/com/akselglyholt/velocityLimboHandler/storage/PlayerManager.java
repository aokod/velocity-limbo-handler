package com.akselglyholt.velocityLimboHandler.storage;

import com.akselglyholt.velocityLimboHandler.VelocityLimboHandler;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.misc.MessageFormatter;
import com.akselglyholt.velocityLimboHandler.misc.Utility;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.dejvokep.boostedyaml.route.Route;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

public class PlayerManager {
    public record QueuedPlayer(UUID uuid, String name) {
    }

    private final PlayerConnectionState connectionState = new PlayerConnectionState();
    private final ReconnectQueueState reconnectQueueState = new ReconnectQueueState(this::removePlayerState, this::getActivePlayer);
    private static String queuePositionMsg;

    public PlayerManager() {
        reloadMessages();
    }

    private boolean isAuthBlocked(Player player) {
        var authManager = VelocityLimboHandler.getAuthManager();
        return authManager != null && authManager.isAuthBlocked(player);
    }

    public void reloadMessages() {
        Messages messages = null;
        var configManager = VelocityLimboHandler.getConfigManager();
        if (configManager != null) {
            messages = configManager.getMessages();
        }
        if (messages != null) {
            queuePositionMsg = messages.raw("queue.joinedPosition");
        } else {
            queuePositionMsg = "";
        }
        if (Messages.isBlankMessage(queuePositionMsg)) {
            var messageConfig = VelocityLimboHandler.getMessageConfig();
            if (messageConfig != null) {
                queuePositionMsg = messageConfig.getString(Route.from("queuePositionJoin"));
            }
        }
    }

    /**
     * Limbo welcome (from messages.yml) plus the "joined queue" position line when the queue is enabled.
     * Call only after the player is registered for queue routing (see {@link #addPlayer}).
     */
    public void sendJoinPlayerMessages(Player player, RegisteredServer registeredServer) {
        Utility.sendWelcomeMessage(player, null);
        if (VelocityLimboHandler.isQueueEnabled() && !Messages.isBlankMessage(queuePositionMsg)) {
            int position = getQueuePosition(player);
            player.sendMessage(MessageFormatter.formatToComponent(queuePositionMsg, player, position));
        }
    }

    /**
     * Registers the player's reconnect target and enqueues them when the queue is enabled.
     * When {@code notifyLimboAndQueue} is true, sends limbo welcome and queue join toast immediately;
     * otherwise use {@link #sendJoinPlayerMessages} from a deferred hook (e.g. after join-message delay).
     *
     * @return {@code true} if this call newly registered the player; {@code false} if already registered or auth-blocked
     */
    public boolean addPlayer(Player player, RegisteredServer registeredServer, boolean notifyLimboAndQueue) {
        UUID playerId = player.getUniqueId();
        if (connectionState.isRegistered(playerId)) {
            return false;
        }

        if (isAuthBlocked(player)) {
            return false;
        }

        String serverName = registeredServer.getServerInfo().getName();
        connectionState.registerPlayer(playerId, serverName);

        if (VelocityLimboHandler.isQueueEnabled()) {
            reconnectQueueState.enqueue(player, registeredServer);
        }

        if (notifyLimboAndQueue) {
            sendJoinPlayerMessages(player, registeredServer);
        }
        return true;
    }

    /** Same as {@link #addPlayer(Player, RegisteredServer, boolean)} with no limbo welcome / queue join toast. */
    public boolean addPlayer(Player player, RegisteredServer registeredServer) {
        return addPlayer(player, registeredServer, false);
    }

    public void removePlayer(Player player) {
        UUID playerId = player.getUniqueId();
        reconnectQueueState.removePlayer(playerId);
        removePlayerState(playerId);
        VelocityLimboHandler.getReconnectBlocker().unblock(playerId);
    }

    public RegisteredServer getPreviousServer(Player player) {
        return connectionState.getRegisteredServer(player.getUniqueId())
                .flatMap(serverName -> VelocityLimboHandler.getProxyServer().getServer(serverName))
                .orElse(VelocityLimboHandler.getDirectConnectServer());
    }

    public boolean isPlayerRegistered(Player player) {
        return connectionState.isRegistered(player.getUniqueId());
    }

    public void addPlayerToQueue(Player player, RegisteredServer server) {
        reconnectQueueState.enqueue(player, server);
    }

    public void removePlayerFromQueue(Player player) {
        reconnectQueueState.removePlayer(player.getUniqueId());
    }

    public Player getNextQueuedPlayer(RegisteredServer server) {
        return reconnectQueueState.getNextQueuedPlayer(server);
    }

    public Player getNextQueuedPlayer(RegisteredServer server, Predicate<UUID> skip) {
        return reconnectQueueState.getNextQueuedPlayer(server, skip);
    }

    public boolean hasQueuedPlayers(RegisteredServer server) {
        return reconnectQueueState.hasQueuedPlayers(server);
    }

    public int getQueuePosition(Player player) {
        RegisteredServer previousServer = getPreviousServer(player);
        return reconnectQueueState.getQueuePosition(player.getUniqueId(), previousServer.getServerInfo().getName());
    }

    public void addPlayerWithIssue(Player player, String issue) {
        connectionState.addConnectionIssue(player.getUniqueId(), issue);
    }

    public boolean hasConnectionIssue(Player player) {
        return connectionState.hasConnectionIssue(player.getUniqueId());
    }

    public String getConnectionIssue(Player player) {
        return connectionState.getConnectionIssue(player.getUniqueId());
    }

    public void removePlayerIssue(Player player) {
        connectionState.removeConnectionIssue(player.getUniqueId());
    }

    public void pruneInactivePlayers() {
        reconnectQueueState.pruneInactivePlayers();
        connectionState.pruneInactivePlayers(this::isInactiveOrMissing);
    }

    public int getQueuedServerCount() {
        pruneInactivePlayers();
        return reconnectQueueState.getQueuedServerCount();
    }

    public int getQueuedPlayerCount() {
        pruneInactivePlayers();
        return reconnectQueueState.getQueuedPlayerCount();
    }

    public Map<String, Integer> getQueuedServerCounts() {
        pruneInactivePlayers();
        return reconnectQueueState.getQueuedServerCounts();
    }

    public List<QueuedPlayer> getQueueForServer(String serverName) {
        return reconnectQueueState.getQueueForServer(serverName);
    }

    public static Player findFirstMaintenanceAllowedPlayer(RegisteredServer server) {
        return VelocityLimboHandler.getPlayerManager().reconnectQueueState.findFirstMaintenanceAllowedPlayer(server);
    }

    public static Player findFirstMaintenanceAllowedPlayer(RegisteredServer server, Predicate<UUID> skip) {
        return VelocityLimboHandler.getPlayerManager().reconnectQueueState.findFirstMaintenanceAllowedPlayer(server, skip);
    }

    public boolean isPlayerConnecting(Player player) {
        return connectionState.isConnecting(player.getUniqueId());
    }

    public void setPlayerConnecting(Player player, Boolean add) {
        connectionState.setConnecting(player.getUniqueId(), add);
    }

    public boolean isInReconnectBackoff(Player player, long nowMs) {
        return connectionState.isInBackoff(player.getUniqueId(), nowMs);
    }

    public boolean isInReconnectBackoff(UUID playerId, long nowMs) {
        return connectionState.isInBackoff(playerId, nowMs);
    }

    public void recordReconnectFailure(Player player, long nowMs, long initialMs, long maxMs, double multiplier) {
        connectionState.recordReconnectFailure(player.getUniqueId(), nowMs, initialMs, maxMs, multiplier);
    }

    public void clearReconnectBackoff(Player player) {
        connectionState.clearBackoff(player.getUniqueId());
    }

    private void removePlayerState(UUID playerId) {
        connectionState.removePlayerState(playerId);
    }

    private Player getActivePlayer(UUID playerId) {
        return VelocityLimboHandler.getProxyServer()
                .getPlayer(playerId)
                .filter(Player::isActive)
                .orElse(null);
    }

    private boolean isInactiveOrMissing(UUID playerId) {
        return getActivePlayer(playerId) == null;
    }
}
