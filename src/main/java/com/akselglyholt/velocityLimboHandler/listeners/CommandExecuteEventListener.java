package com.akselglyholt.velocityLimboHandler.listeners;

import com.akselglyholt.velocityLimboHandler.auth.AuthManager;
import com.akselglyholt.velocityLimboHandler.commands.CommandBlockRule;
import com.akselglyholt.velocityLimboHandler.commands.CommandBlocker;
import com.akselglyholt.velocityLimboHandler.config.ConfigManager;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.proxy.Player;

import java.util.Locale;
import java.util.Set;

public class CommandExecuteEventListener {
    private static final Set<String> UNAUTH_ALLOWED = Set.of(
            "login", "l", "register", "reg", "2fa", "totp", "help"
    );

    private final CommandBlocker commandBlocker;
    private final ConfigManager configManager;
    private final AuthManager authManager;

    public CommandExecuteEventListener(CommandBlocker commandBlocker,
                                       ConfigManager configManager,
                                       AuthManager authManager) {
        this.commandBlocker = commandBlocker;
        this.configManager = configManager;
        this.authManager = authManager;
    }

    @Subscribe
    public void onCommandExecute(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof Player player)) {
            return;
        }

        String command = event.getCommand();
        String commandName = command.split(" ")[0].toLowerCase(Locale.ROOT);

        if (authManager != null && authManager.isAuthBlocked(player) && !UNAUTH_ALLOWED.contains(commandName)) {
            event.setResult(CommandExecuteEvent.CommandResult.denied());
            Messages messages = configManager.getMessages();
            messages.send(player, "auth.session.authenticateFirst");
            return;
        }

        if (player.getCurrentServer().isPresent()) {
            CommandBlockRule rule = commandBlocker.getCommandRules().get(commandName);
            if (rule != null && rule.shouldBlock(player)) {
                event.setResult(CommandExecuteEvent.CommandResult.denied());
                configManager.getMessages().send(player, "general.commandBlocked");
            }
        }
    }
}
