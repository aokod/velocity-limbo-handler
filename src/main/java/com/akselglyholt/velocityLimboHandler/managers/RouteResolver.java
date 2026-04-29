package com.akselglyholt.velocityLimboHandler.managers;

import com.akselglyholt.velocityLimboHandler.VelocityLimboHandler;
import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Picks the backend server a player should land on after limbo.
 *
 * <p>When the normalized handshake virtual host is present:
 * <ol>
 *     <li>Plugin {@code routing.hostnames}, then Velocity {@code [forced-hosts]} (first server),
 *         via {@link HostnameRouting#resolveTargetServerName}.</li>
 *     <li>If that does not resolve to a registered server: {@code previousServer} from this
 *         session, else {@code default-server}. DB {@code last_server} is <strong>not</strong>
 *         used (avoids cross-realm resume when hostname routing fails).</li>
 * </ol>
 *
 * <p>When the virtual host is absent (after normalization):
 * <ol>
 *     <li>DB {@code last_server}, then {@code previousServer}, then {@code default-server}.</li>
 * </ol>
 *
 * <p>Virtual hosts are normalized via {@link HostnameRouting#normalizeVirtualHost} (handshake
 * {@link java.net.InetSocketAddress#getHostString()}, lowercase, trailing dot stripped) so this
 * matches {@link com.akselglyholt.velocityLimboHandler.auth.PreLoginGate} routing hints.
 */
public final class RouteResolver {
    private final ProxyServer proxy;
    private final AccountService accountService;
    private final Map<String, String> hostnameOverrides;
    private final String defaultServerName;

    public RouteResolver(ProxyServer proxy,
                         AccountService accountService,
                         Map<String, String> hostnameOverrides,
                         String defaultServerName) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.accountService = accountService;
        this.hostnameOverrides = hostnameOverrides == null ? Map.of() : Map.copyOf(hostnameOverrides);
        this.defaultServerName = defaultServerName;
    }

    public RegisteredServer resolve(Player player, RegisteredServer previousServer) {
        String who = player != null && player.getUsername() != null ? player.getUsername() : "?";
        String virtualHost = HostnameRouting.normalizeVirtualHost(player.getVirtualHost());
        if (virtualHost != null) {
            String target = HostnameRouting.resolveTargetServerName(
                    virtualHost,
                    hostnameOverrides,
                    proxy.getConfiguration().getForcedHosts());
            RegisteredServer resolved = lookupByName(target);
            if (resolved != null) {
                routingLog(who, virtualHost, target, "hostname", serverName(resolved));
                return resolved;
            }
            if (previousServer != null) {
                routingLog(who, virtualHost, target, "previous", serverName(previousServer));
                return previousServer;
            }
            RegisteredServer def = lookupByName(defaultServerName);
            routingLog(who, virtualHost, target, "default",
                    def != null ? serverName(def) : defaultServerName + "(missing)");
            return def;
        }

        if (accountService != null) {
            Optional<Account> account = accountService.findByUuid(player.getUniqueId());
            if (account.isPresent() && account.get().lastServer() != null) {
                RegisteredServer lastServer = lookupByName(account.get().lastServer());
                if (lastServer != null) {
                    routingLog(who, "(no-vhost)", account.get().lastServer(), "last_server",
                            serverName(lastServer));
                    return lastServer;
                }
            }
        }
        if (previousServer != null) {
            routingLog(who, "(no-vhost)", null, "previous", serverName(previousServer));
            return previousServer;
        }
        RegisteredServer def = lookupByName(defaultServerName);
        routingLog(who, "(no-vhost)", null, "default",
                def != null ? serverName(def) : defaultServerName + "(missing)");
        return def;
    }

    private static String serverName(RegisteredServer server) {
        if (server == null || server.getServerInfo() == null) {
            return "?";
        }
        return server.getServerInfo().getName();
    }

    /** Temporary diagnostic; remove when done debugging hostname routing. */
    private static void routingLog(String username, String vhost, String mapTarget, String outcome,
                                   String chosenServer) {
        VelocityLimboHandler.getLogger().info(String.format(
                "[routing] resolve user=%s vhost=%s mapTarget=%s outcome=%s chosen=%s",
                username,
                vhost == null ? "(null)" : vhost,
                mapTarget == null || mapTarget.isEmpty() ? "(none)" : mapTarget,
                outcome,
                chosenServer));
    }

    private RegisteredServer lookupByName(String name) {
        if (name == null || name.isEmpty()) return null;
        return proxy.getServer(name).orElse(null);
    }
}
