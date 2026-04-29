package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Optional;

public final class TwoFactorCommand implements SimpleCommand {
    private final AuthCommandContext context;
    private final String issuer;

    public TwoFactorCommand(AuthCommandContext context, String issuer) {
        this.context = context;
        this.issuer = issuer == null ? "Velocity" : issuer;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.twoFactor.playersOnly");
            return;
        }
        String denied = context.accountManagementDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        String[] args = invocation.arguments();

        if (args.length == 1 && isNumeric(args[0])
                && context.authManager().getSessionManager().isAwaitingTotp(player.getUniqueId())) {
            handleVerify(player, args[0]);
            return;
        }

        if (args.length < 1) {
            sendUsage(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "enable" -> handleEnable(player);
            case "confirm" -> {
                if (args.length < 2) {
                    context.sendKey(player, "auth.twoFactor.confirmUsage");
                    return;
                }
                handleConfirm(player, args[1]);
            }
            case "disable" -> {
                if (args.length < 2) {
                    context.sendKey(player, "auth.twoFactor.disableUsage");
                    return;
                }
                handleDisable(player, args[1]);
            }
            default -> {
                if (isNumeric(sub)) {
                    handleVerify(player, sub);
                } else {
                    sendUsage(player);
                }
            }
        }
    }

    private void sendUsage(Player player) {
        context.sendKey(player, "auth.twoFactor.usage");
    }

    private static boolean isNumeric(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) return false;
        }
        return true;
    }

    private void handleEnable(Player player) {
        Optional<Account> accountOpt = currentAccount(player);
        if (accountOpt.isEmpty()) return;
        Account account = accountOpt.get();
        if (!context.authManager().getSessionManager().isAuthenticated(player.getUniqueId())) {
            context.sendKey(player, "auth.twoFactor.notLoggedIn");
            return;
        }
        String secret = context.authManager().getTotpService().generateSecret();
        context.authManager().getAccountService().setTotpSecret(account.uuid(), secret, ip(player));
        String provisioning = context.authManager().getTotpService().provisioningUri(issuer, account.username(), secret);
        context.sendKey(player, "auth.twoFactor.enableStarted");
        context.sendKey(player, "auth.twoFactor.enableSecret", Messages.ph("secret", secret));
        context.sendKey(player, "auth.twoFactor.enableProvisioning", Messages.ph("provisioning", provisioning));
        context.sendKey(player, "auth.twoFactor.enableHint");
    }

    private void handleConfirm(Player player, String code) {
        Optional<Account> accountOpt = currentAccount(player);
        if (accountOpt.isEmpty()) return;
        Account account = accountOpt.get();
        if (!account.hasTotp()) {
            context.sendKey(player, "auth.twoFactor.noPendingSetup");
            return;
        }
        boolean ok = context.authManager().getTotpService().verify(account.totpSecret(), code);
        if (!ok) {
            context.sendKey(player, "auth.twoFactor.confirmFail");
            return;
        }
        context.sendKey(player, "auth.twoFactor.confirmSuccess");
    }

    private void handleDisable(Player player, String code) {
        Optional<Account> accountOpt = currentAccount(player);
        if (accountOpt.isEmpty()) return;
        Account account = accountOpt.get();
        if (!account.hasTotp()) {
            context.sendKey(player, "auth.twoFactor.notEnabled");
            return;
        }
        boolean ok = context.authManager().getTotpService().verify(account.totpSecret(), code);
        if (!ok) {
            context.sendKey(player, "auth.twoFactor.disableFail");
            return;
        }
        context.authManager().getAccountService().setTotpSecret(account.uuid(), null, ip(player));
        context.sendKey(player, "auth.twoFactor.disableSuccess");
    }

    private void handleVerify(Player player, String code) {
        Optional<Account> accountOpt = currentAccount(player);
        if (accountOpt.isEmpty()) return;
        Account account = accountOpt.get();
        if (!context.authManager().getSessionManager().isAwaitingTotp(player.getUniqueId())) {
            context.sendKey(player, "auth.twoFactor.notAwaitingTotp");
            return;
        }
        boolean ok = context.authManager().getTotpService().verify(account.totpSecret(), code);
        String ip = ip(player);
        AuthPolicy policy = context.policyFor(player);
        if (!ok) {
            context.authManager().getAccountService().recordLoginFailure(account.uuid(), account.username(), ip, "bad-totp");
            int remaining = context.authManager().getAccountService().remainingLoginAttemptsBeforeLockout(account.uuid(), policy);
            String attemptsStr = remaining == Integer.MAX_VALUE ? "∞" : Integer.toString(Math.max(0, remaining));
            context.sendKey(player, "auth.twoFactor.verifyFail", Messages.ph("attempts", attemptsStr));
            return;
        }
        context.authManager().getAccountService().recordLoginSuccess(account.uuid(), ip, account.lastServer());
        context.sendKey(player, "auth.login.success");
        context.authManager().markAuthenticated(player, true);
    }

    private Optional<Account> currentAccount(Player player) {
        Optional<Account> accountOpt = context.authManager().getAccountService().findByUuid(player.getUniqueId());
        if (accountOpt.isEmpty() || accountOpt.get().premium()) {
            context.sendKey(player, "auth.twoFactor.premiumBlocked");
            return Optional.empty();
        }
        return accountOpt;
    }

    private static String ip(Player player) {
        InetSocketAddress address = player.getRemoteAddress();
        return address == null ? null : address.getAddress().getHostAddress();
    }
}
