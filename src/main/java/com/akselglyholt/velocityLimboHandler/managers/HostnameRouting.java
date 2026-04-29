package com.akselglyholt.velocityLimboHandler.managers;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Shared virtual-host normalization and the first-hop target server name used by
 * {@link RouteResolver} and {@link com.akselglyholt.velocityLimboHandler.auth.PreLoginGate}
 * so pre-login auth routes agree with post-limbo routing.
 */
public final class HostnameRouting {
    private HostnameRouting() {
    }

    /**
     * Host string from the handshake address: {@link InetSocketAddress#getHostString()},
     * lowercased, trimmed, trailing DNS dots removed. Null when missing or blank.
     */
    public static String normalizeVirtualHost(Optional<InetSocketAddress> address) {
        if (address == null || address.isEmpty()) {
            return null;
        }
        String host = address.get().getHostString();
        return normalizeHostnameString(host);
    }

    /**
     * Normalizes a hostname for map lookups (routing.hostnames, forced-hosts keys).
     */
    public static String normalizeHostnameString(String host) {
        if (host == null) {
            return null;
        }
        String trimmed = host.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        while (lower.endsWith(".")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        return lower.isEmpty() ? null : lower;
    }

    /**
     * First non-blank server name from: (1) {@code hostnameRoutes} for the host,
     * (2) first entry in {@code forcedHosts} for a key matching the host case-insensitively.
     *
     * @param normalizedHost output of {@link #normalizeVirtualHost} or {@link #normalizeHostnameString}
     */
    public static String resolveTargetServerName(String normalizedHost,
                                                 Map<String, String> hostnameRoutes,
                                                 Map<String, List<String>> forcedHosts) {
        if (normalizedHost == null || normalizedHost.isEmpty()) {
            return null;
        }
        Map<String, String> routes = hostnameRoutes == null ? Map.of() : hostnameRoutes;
        String fromRoutes = routes.get(normalizedHost);
        if (fromRoutes != null && !fromRoutes.isBlank()) {
            return fromRoutes.trim();
        }
        Map<String, List<String>> forced = forcedHosts == null ? Map.of() : forcedHosts;
        List<String> list = forced.get(normalizedHost);
        if (list == null || list.isEmpty()) {
            for (Map.Entry<String, List<String>> entry : forced.entrySet()) {
                String key = entry.getKey();
                if (key != null && key.equalsIgnoreCase(normalizedHost)) {
                    list = entry.getValue();
                    break;
                }
            }
        }
        if (list == null || list.isEmpty()) {
            return null;
        }
        String first = list.get(0);
        return first == null || first.isBlank() ? null : first.trim();
    }

    /**
     * Like {@link #resolveTargetServerName(String, Map, Map)} but accepts a non-normalized host.
     */
    public static String resolveTargetServerNameFromRawHost(String rawHost,
                                                            Map<String, String> hostnameRoutes,
                                                            Map<String, List<String>> forcedHosts) {
        return resolveTargetServerName(normalizeHostnameString(rawHost), hostnameRoutes, forcedHosts);
    }
}
