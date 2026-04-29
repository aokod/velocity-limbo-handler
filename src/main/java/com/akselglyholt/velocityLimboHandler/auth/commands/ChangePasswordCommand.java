package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.auth.ValidationRules;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Optional;

public final class ChangePasswordCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public ChangePasswordCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.changepassword.playersOnly");
            return;
        }
        String denied = context.accountManagementDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        if (!context.authManager().getSessionManager().isAuthenticated(player.getUniqueId())) {
            context.sendKey(source, "auth.changepassword.notLoggedIn");
            return;
        }
        String[] args = invocation.arguments();
        if (args.length < 2) {
            context.sendKey(source, "auth.changepassword.usage");
            return;
        }

        char[] current = args[0].toCharArray();
        char[] next = args[1].toCharArray();

        Optional<Account> accountOpt = context.authManager().getAccountService().findByUuid(player.getUniqueId());
        if (accountOpt.isEmpty() || accountOpt.get().premium()) {
            Arrays.fill(current, '\0');
            Arrays.fill(next, '\0');
            context.sendKey(source, "auth.changepassword.premiumOnly");
            return;
        }
        Account account = accountOpt.get();

        boolean ok = context.authManager().getAccountService().verifyPassword(account, current);
        if (!ok) {
            context.sendKey(source, "auth.changepassword.wrongOld");
            Arrays.fill(next, '\0');
            return;
        }
        if (!ValidationRules.isValidPassword(next)) {
            context.sendKey(source, "auth.changepassword.weakNew");
            Arrays.fill(next, '\0');
            return;
        }

        AuthPolicy policy = context.policyFor(player);
        try {
            context.authManager().getAccountService().changePassword(player.getUniqueId(), next, ip(player), policy);
            context.sendKey(source, "auth.changepassword.success");
        } finally {
            // AccountService wipes the char[] after hashing.
        }
        context.authManager().getSessionManager().forgetAllTrusts(player.getUniqueId());
    }

    private static String ip(Player player) {
        InetSocketAddress address = player.getRemoteAddress();
        return address == null ? null : address.getAddress().getHostAddress();
    }
}
