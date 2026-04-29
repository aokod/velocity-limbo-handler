package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Optional;

public final class EmailCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public EmailCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.email.playersOnly");
            return;
        }
        String denied = context.accountManagementDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        if (!context.authManager().getSessionManager().isAuthenticated(player.getUniqueId())) {
            context.sendKey(source, "auth.email.notLoggedIn");
            return;
        }

        String[] args = invocation.arguments();
        Optional<Account> accountOpt = context.authManager().getAccountService().findByUuid(player.getUniqueId());
        if (accountOpt.isEmpty() || accountOpt.get().premium()) {
            context.sendKey(source, "auth.email.premiumOnly");
            return;
        }
        Account account = accountOpt.get();

        if (args.length == 0) {
            if (account.email() == null || account.email().isEmpty()) {
                context.sendKey(source, "auth.email.showNone");
            } else {
                context.sendKey(source, "auth.email.showSet", Messages.ph("email", account.email()));
            }
            return;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "set" -> {
                if (args.length < 2) {
                    context.sendKey(source, "auth.email.setUsage");
                    return;
                }
                try {
                    context.authManager().getAccountService().setEmail(
                            player.getUniqueId(), args[1].toLowerCase(Locale.ROOT), ip(player));
                    context.sendKey(source, "auth.email.setSuccess");
                } catch (IllegalArgumentException exception) {
                    context.sendKey(source, "auth.email.setInvalid");
                }
            }
            case "clear" -> {
                context.authManager().getAccountService().setEmail(player.getUniqueId(), null, ip(player));
                context.sendKey(source, "auth.email.clearSuccess");
            }
            default -> context.sendKey(source, "auth.email.usage");
        }
    }

    private static String ip(Player player) {
        InetSocketAddress address = player.getRemoteAddress();
        return address == null ? null : address.getAddress().getHostAddress();
    }
}
