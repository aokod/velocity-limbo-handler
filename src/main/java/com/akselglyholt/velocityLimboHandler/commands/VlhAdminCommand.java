package com.akselglyholt.velocityLimboHandler.commands;

import com.akselglyholt.velocityLimboHandler.VelocityLimboHandler;
import com.akselglyholt.velocityLimboHandler.config.ConfigManager;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.storage.PlayerManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class VlhAdminCommand implements SimpleCommand {
    private static final String ADMIN_PERMISSION = "vlh.admin";
    private static final String RELOAD_PERMISSION = "vlh.admin.reload";
    private static final String STATUS_PERMISSION = "vlh.admin.status";
    private static final String QUEUE_PERMISSION = "vlh.admin.queue";

    private static final int QUEUE_PAGE_SIZE = 10;

    private volatile Messages messages;

    public VlhAdminCommand(Messages messages) {
        this.messages = messages;
    }

    public void setMessages(Messages messages) {
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();

        if (!source.hasPermission(ADMIN_PERMISSION)) {
            messages.send(source, "admin.vlh.noPermission");
            return;
        }

        String[] arguments = invocation.arguments();
        if (arguments.length == 0) {
            sendUsage(source);
            return;
        }

        String subcommand = arguments[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "reload" -> handleReload(source);
            case "status" -> handleStatus(source);
            case "queue" -> handleQueue(source, arguments);
            default -> sendUsage(source);
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!invocation.source().hasPermission(ADMIN_PERMISSION)) {
            return Collections.emptyList();
        }

        String[] arguments = invocation.arguments();
        if (arguments.length == 0) {
            return Arrays.asList("reload", "status", "queue");
        }

        if (arguments.length == 1) {
            String input = arguments[0].toLowerCase(Locale.ROOT);
            return Arrays.asList("reload", "status", "queue").stream()
                    .filter(subcommand -> subcommand.startsWith(input))
                    .toList();
        }

        if (arguments.length == 2 && arguments[0].equalsIgnoreCase("queue")
                && invocation.source().hasPermission(QUEUE_PERMISSION)) {
            String input = arguments[1].toLowerCase(Locale.ROOT);
            return VelocityLimboHandler.getProxyServer().getAllServers().stream()
                    .map(registeredServer -> registeredServer.getServerInfo().getName())
                    .sorted()
                    .filter(serverName -> serverName.toLowerCase(Locale.ROOT).startsWith(input))
                    .toList();
        }

        return Collections.emptyList();
    }

    private void handleReload(CommandSource source) {
        if (!source.hasPermission(RELOAD_PERMISSION)) {
            messages.send(source, "admin.vlh.noReloadPermission");
            return;
        }

        ConfigManager configManager = VelocityLimboHandler.getConfigManager();

        try {
            configManager.load();
            VelocityLimboHandler.getInstance().applyReloadedMessagesFromConfig();
            VelocityLimboHandler.getPlayerManager().reloadMessages();
            VelocityLimboHandler.getInstance().reloadTasks();
            configManager.getMessages().send(source, "admin.vlh.reloadSuccess");
        } catch (IOException exception) {
            messages.send(source, "admin.vlh.reloadFail",
                    Messages.ph("error", exception.getMessage() == null ? "unknown" : exception.getMessage()));
            VelocityLimboHandler.getLogger().severe("Failed to reload configuration: " + exception.getMessage());
        }
    }

    private void handleStatus(CommandSource source) {
        if (!source.hasPermission(STATUS_PERMISSION)) {
            messages.send(source, "admin.vlh.noStatusPermission");
            return;
        }

        PlayerManager playerManager = VelocityLimboHandler.getPlayerManager();
        RegisteredServer limboServer = VelocityLimboHandler.getLimboServer();

        String limboName = limboServer != null ? limboServer.getServerInfo().getName() : "";
        int queuedServers = playerManager.getQueuedServerCount();
        int queuedPlayers = playerManager.getQueuedPlayerCount();
        String queueState = VelocityLimboHandler.isQueueEnabled() ? "&aEnabled" : "&cDisabled";

        messages.send(source, "admin.vlh.border");
        messages.send(source, "admin.vlh.statusTitle");
        messages.send(source, "admin.vlh.statusLimbo", Messages.ph("server", limboName.isEmpty() ? "Not configured" : limboName));
        messages.send(source, "admin.vlh.statusQueueEnabled", Messages.ph("queue_state", queueState));
        messages.send(source, "admin.vlh.statusQueuedServers", Messages.ph("count", Integer.toString(queuedServers)));
        messages.send(source, "admin.vlh.statusQueuedPlayers", Messages.ph("count", Integer.toString(queuedPlayers)));
        messages.send(source, "admin.vlh.border");
    }

    private void handleQueue(CommandSource source, String[] arguments) {
        if (!source.hasPermission(QUEUE_PERMISSION)) {
            messages.send(source, "admin.vlh.noQueuePermission");
            return;
        }

        if (arguments.length == 1) {
            showQueueOverview(source, 1);
            return;
        }

        String serverOrPage = arguments[1];
        if (isPositiveInteger(serverOrPage)) {
            showQueueOverview(source, Integer.parseInt(serverOrPage));
            return;
        }

        String serverName = serverOrPage;
        int page = arguments.length >= 3 ? parsePositiveInteger(arguments[2], 1) : 1;
        showServerQueue(source, serverName, page);
    }

    private void showQueueOverview(CommandSource source, int requestedPage) {
        PlayerManager playerManager = VelocityLimboHandler.getPlayerManager();
        List<Map.Entry<String, Integer>> serverQueues = playerManager.getQueuedServerCounts().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .toList();

        if (serverQueues.isEmpty()) {
            messages.send(source, "admin.vlh.queueOverviewEmpty");
            return;
        }

        int totalPages = getTotalPages(serverQueues.size(), QUEUE_PAGE_SIZE);
        int currentPage = clampPage(requestedPage, totalPages);
        int startIndex = (currentPage - 1) * QUEUE_PAGE_SIZE;
        int endIndex = Math.min(startIndex + QUEUE_PAGE_SIZE, serverQueues.size());

        messages.send(source, "admin.vlh.border");
        messages.send(source, "admin.vlh.queueOverviewTitle");

        for (int i = startIndex; i < endIndex; i++) {
            Map.Entry<String, Integer> entry = serverQueues.get(i);
            String label = entry.getValue() == 1 ? "player" : "players";
            messages.send(source, "admin.vlh.queueOverviewRow",
                    Messages.ph("server", entry.getKey()),
                    Messages.ph("player_count", Integer.toString(entry.getValue())),
                    Messages.ph("player_label", label));
        }

        messages.send(source, "admin.vlh.pagination",
                Messages.ph("current_page", Integer.toString(currentPage)),
                Messages.ph("total_pages", Integer.toString(totalPages)));
        messages.send(source, "admin.vlh.border");
    }

    private void showServerQueue(CommandSource source, String serverName, int requestedPage) {
        PlayerManager playerManager = VelocityLimboHandler.getPlayerManager();
        List<PlayerManager.QueuedPlayer> queue = playerManager.getQueueForServer(serverName);

        if (queue.isEmpty()) {
            messages.send(source, "admin.vlh.queueServerEmpty", Messages.ph("server", serverName));
            return;
        }

        int totalPages = getTotalPages(queue.size(), QUEUE_PAGE_SIZE);
        int currentPage = clampPage(requestedPage, totalPages);
        int startIndex = (currentPage - 1) * QUEUE_PAGE_SIZE;
        int endIndex = Math.min(startIndex + QUEUE_PAGE_SIZE, queue.size());

        messages.send(source, "admin.vlh.border");
        messages.send(source, "admin.vlh.queueServerTitle", Messages.ph("server", serverName));

        for (int i = startIndex; i < endIndex; i++) {
            PlayerManager.QueuedPlayer queuedPlayer = queue.get(i);
            int position = i + 1;
            messages.send(source, "admin.vlh.queueRow",
                    Messages.ph("position", Integer.toString(position)),
                    Messages.ph("name", queuedPlayer.name()),
                    Messages.ph("uuid", queuedPlayer.uuid().toString()));
        }

        messages.send(source, "admin.vlh.pagination",
                Messages.ph("current_page", Integer.toString(currentPage)),
                Messages.ph("total_pages", Integer.toString(totalPages)));
        messages.send(source, "admin.vlh.border");
    }

    private int getTotalPages(int itemCount, int pageSize) {
        return Math.max(1, (int) Math.ceil((double) itemCount / pageSize));
    }

    private int clampPage(int requestedPage, int totalPages) {
        return Math.max(1, Math.min(requestedPage, totalPages));
    }

    private boolean isPositiveInteger(String input) {
        try {
            return Integer.parseInt(input) > 0;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private int parsePositiveInteger(String input, int fallback) {
        try {
            int parsed = Integer.parseInt(input);
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void sendUsage(CommandSource source) {
        messages.send(source, "admin.vlh.usageHeader");
        messages.send(source, "admin.vlh.usageReload");
        messages.send(source, "admin.vlh.usageStatus");
        messages.send(source, "admin.vlh.usageQueue");
    }
}
