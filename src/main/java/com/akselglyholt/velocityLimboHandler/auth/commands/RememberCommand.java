package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.Locale;

public final class RememberCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public RememberCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.remember.playersOnly");
            return;
        }
        String denied = context.accountManagementDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        if (!context.authManager().getSessionManager().isAuthenticated(player.getUniqueId())) {
            context.sendKey(source, "auth.remember.notLoggedIn");
            return;
        }
        String[] args = invocation.arguments();
        if (args.length == 0) {
            context.sendKey(source, "auth.remember.usage");
            return;
        }
        String choice = args[0].toLowerCase(Locale.ROOT);
        switch (choice) {
            case "yes", "y", "on", "true" -> {
                context.authManager().consumeRememberChoice(player, true);
                context.sendKey(source, "auth.remember.yes");
            }
            case "no", "n", "off", "false" -> {
                context.authManager().consumeRememberChoice(player, false);
                context.sendKey(source, "auth.remember.no");
            }
            case "forget", "reset" -> {
                context.authManager().getSessionManager().forgetAllTrusts(player.getUniqueId());
                context.sendKey(source, "auth.remember.forget");
            }
            default -> context.sendKey(source, "auth.remember.usage");
        }
    }
}
