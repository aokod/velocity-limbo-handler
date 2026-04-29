package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.util.Optional;

public final class LogoutCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public LogoutCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.logout.playersOnly");
            return;
        }
        String denied = context.accountManagementDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        AccountService accountService = context.authManager().getAccountService();
        Optional<Account> accountOpt = accountService.findByUuid(player.getUniqueId())
                .or(() -> accountService.findByUsername(player.getUsername()));
        boolean hasCrackedAccount = accountOpt.isPresent() && !accountOpt.get().premium();
        if (!hasCrackedAccount) {
            context.sendKey(source, accountOpt.isEmpty() ? "auth.logout.noAccount" : "auth.logout.notLoggedIn");
            return;
        }
        if (!context.authManager().getSessionManager().isAuthenticated(player.getUniqueId())) {
            context.sendKey(source, "auth.logout.notLoggedIn");
            return;
        }
        context.authManager().forceLogout(player);
        context.sendKey(source, "auth.logout.success");
    }
}
