package com.akselglyholt.velocityLimboHandler.auth;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Ordered set of {@link AuthRoute}s plus the implicit "default" route.
 *
 * <p>Resolution rules:
 * <ol>
 *     <li>{@link #resolveByHostname(String)} - the first route whose {@code hostnames}
 *         list contains the given host (case-insensitive). Falls back to the default
 *         route if nothing matches.</li>
 *     <li>{@link #resolveByServerName(String)} - same, but matching on {@code servers}.</li>
 *     <li>{@link #resolveForPreLogin(String, Supplier)} - hostname first, then target
 *         server (resolved lazily via the supplier), then default.</li>
 * </ol>
 */
public final class AuthRouteTable {
    public static final String DEFAULT_LABEL = "default";

    private final AuthRoute defaultRoute;
    private final List<AuthRoute> namedRoutes;

    public AuthRouteTable(AuthRoute defaultRoute, List<AuthRoute> namedRoutes) {
        this.defaultRoute = Objects.requireNonNull(defaultRoute, "defaultRoute");
        this.namedRoutes = namedRoutes == null ? List.of() : List.copyOf(namedRoutes);
    }

    public AuthRoute defaultRoute() {
        return defaultRoute;
    }

    public AuthPolicy defaultPolicy() {
        return defaultRoute.policy();
    }

    public List<AuthRoute> namedRoutes() {
        return Collections.unmodifiableList(namedRoutes);
    }

    /**
     * @return all routes in resolution order: named routes first, default last.
     */
    public List<AuthRoute> allRoutes() {
        return List.copyOf(namedRoutes);
    }

    public AuthRoute resolveByHostname(String hostname) {
        if (hostname == null || hostname.isEmpty()) return defaultRoute;
        for (AuthRoute route : namedRoutes) {
            if (route.matchesHostname(hostname)) return route;
        }
        return defaultRoute;
    }

    public AuthRoute resolveByServerName(String serverName) {
        if (serverName == null || serverName.isEmpty()) return defaultRoute;
        for (AuthRoute route : namedRoutes) {
            if (route.matchesServer(serverName)) return route;
        }
        return defaultRoute;
    }

    /**
     * Resolve the route for a PreLogin connection. Hostname has priority; if no route
     * lists the hostname explicitly, the {@code targetServerResolver} is consulted to
     * find the server the player would be routed to (via Velocity forced-hosts or our
     * post-auth hostname map), and that server name is matched against route
     * {@code servers} lists. If still nothing matches, the default route wins.
     */
    public AuthRoute resolveForPreLogin(String hostname, Supplier<String> targetServerResolver) {
        if (hostname != null && !hostname.isEmpty()) {
            String lower = hostname.toLowerCase(Locale.ROOT);
            for (AuthRoute route : namedRoutes) {
                if (route.matchesHostname(lower)) return route;
            }
        }
        if (targetServerResolver != null) {
            String resolved = targetServerResolver.get();
            if (resolved != null && !resolved.isEmpty()) {
                for (AuthRoute route : namedRoutes) {
                    if (route.matchesServer(resolved)) return route;
                }
            }
        }
        return defaultRoute;
    }

    /**
     * Look up a route by its label. Returns the default route if the label is
     * {@code null} or does not match a named route.
     */
    public AuthRoute resolveByLabel(String label) {
        if (label == null || label.isEmpty() || DEFAULT_LABEL.equalsIgnoreCase(label)) {
            return defaultRoute;
        }
        for (AuthRoute route : namedRoutes) {
            if (route.label().equalsIgnoreCase(label)) return route;
        }
        return defaultRoute;
    }

    public Optional<AuthRoute> findByLabel(String label) {
        if (label == null || label.isEmpty()) return Optional.empty();
        if (DEFAULT_LABEL.equalsIgnoreCase(label)) return Optional.of(defaultRoute);
        for (AuthRoute route : namedRoutes) {
            if (route.label().equalsIgnoreCase(label)) return Optional.of(route);
        }
        return Optional.empty();
    }
}
