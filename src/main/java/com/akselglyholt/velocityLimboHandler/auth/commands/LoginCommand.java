package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Optional;

public final class LoginCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public LoginCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.login.playersOnly");
            return;
        }
        String denied = context.registrationDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        Optional<String> loginExit = context.loginEarlyExitKey(player);
        if (loginExit.isPresent()) {
            context.sendKey(source, loginExit.get());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1) {
            context.sendKey(source, "auth.login.usage");
            return;
        }

        AccountService accountService = context.authManager().getAccountService();
        Optional<Account> accountOpt = accountService.findByUuid(player.getUniqueId())
                .or(() -> accountService.findByUsername(player.getUsername()));

        if (accountOpt.isEmpty()) {
            context.sendKey(source, "auth.login.noAccount");
            return;
        }
        Account account = accountOpt.get();

        if (account.premium()) {
            context.sendKey(source, "auth.login.premiumUseClient");
            return;
        }

        AuthPolicy policy = context.policyFor(player);
        if (accountService.isLockedOut(account.uuid(), policy)) {
            context.sendKey(source, "auth.login.lockedOut");
            return;
        }

        char[] password = args[0].toCharArray();
        boolean ok;
        try {
            ok = accountService.verifyPassword(account, password);
        } finally {
            Arrays.fill(password, '\0');
        }

        String ip = ip(player);
        if (!ok) {
            accountService.recordLoginFailure(account.uuid(), account.username(), ip, "bad-password");
            int remaining = accountService.remainingLoginAttemptsBeforeLockout(account.uuid(), policy);
            String attemptsStr = remaining == Integer.MAX_VALUE ? "∞" : Integer.toString(Math.max(0, remaining));
            context.sendKey(source, "auth.login.fail", Messages.ph("attempts", attemptsStr));
            return;
        }

        if (account.hasTotp()) {
            context.authManager().getSessionManager().markAwaitingTotp(account.uuid());
            context.sendKey(source, "auth.login.promptTotp");
            return;
        }

        accountService.recordLoginSuccess(account.uuid(), ip, account.lastServer());
        context.sendKey(source, "auth.login.success");
        context.authManager().markAuthenticated(player, true);
    }

    private static String ip(Player player) {
        InetSocketAddress address = player.getRemoteAddress();
        return address == null ? null : address.getAddress().getHostAddress();
    }
}
