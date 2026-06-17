package com.akselglyholt.velocityLimboHandler.auth.commands;

import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.auth.ValidationRules;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;

import java.net.InetSocketAddress;
import java.util.Locale;

public final class RegisterCommand implements SimpleCommand {
    private final AuthCommandContext context;

    public RegisterCommand(AuthCommandContext context) {
        this.context = context;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            context.sendKey(source, "auth.register.playersOnly");
            return;
        }
        String denied = context.registrationDeniedKey(player);
        if (denied != null) {
            context.sendKey(source, denied);
            return;
        }
        if (context.authManager().getAccountService().findByUuid(player.getUniqueId())
                .map(account -> account.premium() && account.hasPassword())
                .orElse(false)) {
            context.sendKey(source, "auth.register.alreadyLinkedPremium");
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 2) {
            context.sendKey(source, "auth.register.usage");
            return;
        }

        char[] password = args[0].toCharArray();
        char[] confirm = args[1].toCharArray();
        if (!java.util.Arrays.equals(password, confirm)) {
            context.sendKey(source, "auth.register.mismatch");
            java.util.Arrays.fill(password, '\0');
            java.util.Arrays.fill(confirm, '\0');
            return;
        }
        java.util.Arrays.fill(confirm, '\0');

        if (!ValidationRules.isValidPassword(password)) {
            context.sendKey(source, "auth.register.weak");
            java.util.Arrays.fill(password, '\0');
            return;
        }

        String email = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : null;
        String ip = ip(player);

        AuthPolicy policy = context.policyFor(player);
        AccountService.RegistrationResult result = context.authManager().getAccountService()
                .register(player.getUniqueId(), player.getUsername(), password, email, ip, policy);

        if (!result.success()) {
            String key = switch (result.errorCode()) {
                case "username-taken" -> "auth.register.errors.usernameTaken";
                case "name-reserved" -> "auth.register.errors.nameReserved";
                case "already-registered" -> "auth.register.errors.alreadyRegistered";
                case "weak-password" -> "auth.register.weak";
                case "invalid-email" -> "auth.register.errors.invalidEmail";
                case "email-required" -> "auth.register.errors.emailRequired";
                case "invalid-username" -> "auth.register.errors.invalidUsername";
                default -> "auth.register.errors.generic";
            };
            if ("auth.register.errors.generic".equals(key)) {
                context.sendKey(source, key, Messages.ph("error", result.errorCode() == null ? "unknown" : result.errorCode()));
            } else {
                context.sendKey(source, key);
            }
            return;
        }

        context.authManager().markAuthenticated(player, true);
        context.sendKey(source, "auth.register.success", Messages.ph("username", result.account().username()));
    }

    private static String ip(Player player) {
        InetSocketAddress address = player.getRemoteAddress();
        return address == null ? null : address.getAddress().getHostAddress();
    }
}
