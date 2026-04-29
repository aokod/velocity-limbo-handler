package com.akselglyholt.velocityLimboHandler.tasks;

import com.akselglyholt.velocityLimboHandler.config.ConfigManager;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.misc.MessageFormatter;
import com.akselglyholt.velocityLimboHandler.misc.Utility;
import com.akselglyholt.velocityLimboHandler.storage.PlayerManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;

public class QueueNotifierTask implements Runnable {
    private final RegisteredServer limboServer;
    private final PlayerManager playerManager;
    private final ConfigManager configManager;

    public QueueNotifierTask(RegisteredServer limboServer, PlayerManager playerManager, ConfigManager configManager) {
        this.limboServer = limboServer;
        this.playerManager = playerManager;
        this.configManager = configManager;
    }

    @Override
    public void run() {
        Messages messages = configManager.getMessages();
        for (Player player : limboServer.getPlayersConnected()) {
            // Auth-limbo players are not waiting for a backend; suppress all queue/maintenance toasts.
            if (!playerManager.isPlayerRegistered(player)) continue;

            if (playerManager.hasConnectionIssue(player)) {
                String issue = playerManager.getConnectionIssue(player);

                if ("banned".equals(issue)) {
                    messages.send(player, "queue.bannedKick");
                } else if ("not_whitelisted".equals(issue)) {
                    messages.send(player, "queue.notWhitelistedKick");
                }
                continue;
            }

            RegisteredServer previousServer = playerManager.getPreviousServer(player);

            if (Utility.isServerInMaintenance(previousServer.getServerInfo().getName())) {
                messages.send(player, "queue.maintenanceKick");
                continue;
            }

            if (!configManager.isQueueEnabled()) continue;

            int position = playerManager.getQueuePosition(player);
            if (position == -1) continue;
            String raw = configManager.getQueuePositionMsg();
            player.sendMessage(MessageFormatter.formatToComponent(raw, player, position));
        }
    }
}
