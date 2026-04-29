package com.akselglyholt.velocityLimboHandler.auth;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * A labelled auth policy grouping. Matches on connecting virtual host or, as a
 * secondary lookup, resolved target server name.
 *
 * <p>Modelled after the routes block in
 * <a href="https://github.com/aokod/VelocityVoteListener/blob/master/src/main/resources/config.yml">
 * VelocityVoteListener</a>: a labelled map where each entry lists the hostnames and/or
 * servers it applies to and the policy it applies.
 */
public record AuthRoute(
        String label,
        List<String> hostnames,
        List<String> servers,
        AuthPolicy policy
) {
    public AuthRoute {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(policy, "policy");
        hostnames = hostnames == null ? List.of() : List.copyOf(hostnames);
        servers = servers == null ? List.of() : List.copyOf(servers);
    }

    public boolean matchesHostname(String hostname) {
        if (hostname == null || hostname.isEmpty()) return false;
        String lower = hostname.toLowerCase(Locale.ROOT);
        for (String candidate : hostnames) {
            if (candidate != null && candidate.toLowerCase(Locale.ROOT).equals(lower)) {
                return true;
            }
        }
        return false;
    }

    public boolean matchesServer(String serverName) {
        if (serverName == null || serverName.isEmpty()) return false;
        String lower = serverName.toLowerCase(Locale.ROOT);
        for (String candidate : servers) {
            if (candidate != null && candidate.toLowerCase(Locale.ROOT).equals(lower)) {
                return true;
            }
        }
        return false;
    }
}
