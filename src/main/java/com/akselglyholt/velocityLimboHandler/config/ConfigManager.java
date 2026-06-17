package com.akselglyholt.velocityLimboHandler.config;

import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.auth.AuthRoute;
import com.akselglyholt.velocityLimboHandler.auth.AuthRouteTable;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.storage.Database;
import dev.dejvokep.boostedyaml.YamlDocument;
import dev.dejvokep.boostedyaml.block.implementation.Section;
import dev.dejvokep.boostedyaml.dvs.versioning.BasicVersioning;
import dev.dejvokep.boostedyaml.route.Route;
import dev.dejvokep.boostedyaml.settings.dumper.DumperSettings;
import dev.dejvokep.boostedyaml.settings.general.GeneralSettings;
import dev.dejvokep.boostedyaml.settings.loader.LoaderSettings;
import dev.dejvokep.boostedyaml.settings.updater.UpdaterSettings;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

public class ConfigManager {
    private final Path dataDirectory;
    private final Logger logger;
    private YamlDocument config;
    private YamlDocument messageConfig;
    private Messages messages;

    private String bannedMsg;
    private String whitelistedMsg;
    private String maintenanceModeMsg;
    private String queuePositionMsg;
    private String queuePositionJoinMsg;
    private String commandBlockedMsg;

    private String limboName;
    private String directConnectServerName;
    private int taskInterval;
    private int queueNotifyInterval;
    private long joinMessageDelayMs;
    private boolean queueEnabled;
    private List<String> disabledCommands;
    private long reconnectBackoffInitialMs;
    private long reconnectBackoffMaxMs;
    private double reconnectBackoffMultiplier;

    private String serverName;
    private String defaultServer;

    public ConfigManager(Path dataDirectory, Logger logger) {
        this.dataDirectory = dataDirectory;
        this.logger = logger;
    }

    public void load() throws IOException {
        config = YamlDocument.create(
                new File(dataDirectory.toFile(), "config.yml"),
                Objects.requireNonNull(getClass().getResourceAsStream("/config.yml")),
                GeneralSettings.DEFAULT,
                LoaderSettings.builder().setAutoUpdate(true).build(),
                DumperSettings.DEFAULT,
                UpdaterSettings.builder().setVersioning(new BasicVersioning("file-version")).setOptionSorting(UpdaterSettings.OptionSorting.SORT_BY_DEFAULTS).build()
        );

        messageConfig = YamlDocument.create(
                new File(dataDirectory.toFile(), "messages.yml"),
                Objects.requireNonNull(getClass().getResourceAsStream("/messages.yml")),
                GeneralSettings.DEFAULT,
                LoaderSettings.builder().setAutoUpdate(true).build(),
                DumperSettings.DEFAULT,
                UpdaterSettings.builder().setVersioning(new BasicVersioning("file-version")).setOptionSorting(UpdaterSettings.OptionSorting.SORT_BY_DEFAULTS).build()
        );

        config.update();
        config.save();

        messageConfig.update();
        messageConfig.save();

        this.messages = new Messages(messageConfig, logger);
        cacheValues();
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        return fallback == null ? "" : fallback;
    }

    private void cacheValues() {
        bannedMsg = firstNonBlank(messages.raw("queue.bannedKick"),
                messageConfig.getString(Route.from("bannedMessage")));
        whitelistedMsg = firstNonBlank(messages.raw("queue.notWhitelistedKick"),
                messageConfig.getString(Route.from("notWhitelisted")));
        maintenanceModeMsg = firstNonBlank(messages.raw("queue.maintenanceKick"),
                messageConfig.getString(Route.from("maintenanceMode")));
        queuePositionMsg = firstNonBlank(messages.raw("queue.positionUpdate"),
                messageConfig.getString(Route.from("queuePosition")));
        queuePositionJoinMsg = firstNonBlank(messages.raw("queue.joinedPosition"),
                messageConfig.getString(Route.from("queuePositionJoin")));
        commandBlockedMsg = firstNonBlank(messages.raw("general.commandBlocked"),
                messageConfig.getString(Route.from("commandBlocked")));

        limboName = config.getString(Route.from("limbo-name"));
        directConnectServerName = config.getString(Route.from("direct-connect-server"));
        taskInterval = config.getInt(Route.from("task-interval"));
        queueNotifyInterval = config.getInt(Route.from("queue-notify-interval"));
        joinMessageDelayMs = Math.max(0L, config.getInt(Route.from("join-message-delay-ms"), 250));
        queueEnabled = config.getBoolean(Route.from("queue-enabled"), true);
        disabledCommands = config.getStringList("disabled-commands");
        serverName = config.getString(Route.from("server-name"), "Velocity");
        defaultServer = config.getString(Route.from("routing", "default-server"),
                directConnectServerName == null ? "lobby" : directConnectServerName);

        reconnectBackoffInitialMs = Math.max(0L,
                config.getInt(Route.from("reconnect-backoff", "initial-ms"), 1500));
        reconnectBackoffMaxMs = Math.max(reconnectBackoffInitialMs,
                config.getInt(Route.from("reconnect-backoff", "max-ms"), 30000));
        double multiplier = config.getDouble(Route.from("reconnect-backoff", "multiplier"), 2.0);
        if (multiplier < 1.0) multiplier = 1.0;
        reconnectBackoffMultiplier = multiplier;
    }

    public YamlDocument getConfig() { return config; }
    public YamlDocument getMessageConfig() { return messageConfig; }

    public Messages getMessages() {
        return messages;
    }

    public String getBannedMsg() { return bannedMsg; }
    public String getWhitelistedMsg() { return whitelistedMsg; }
    public String getMaintenanceModeMsg() { return maintenanceModeMsg; }
    public String getQueuePositionMsg() { return queuePositionMsg; }
    public String getQueuePositionJoinMsg() { return queuePositionJoinMsg; }
    public String getCommandBlockedMsg() { return commandBlockedMsg; }

    public String getLimboName() { return limboName; }
    public String getDirectConnectServerName() { return directConnectServerName; }
    public int getTaskInterval() { return taskInterval; }
    public int getQueueNotifyInterval() { return queueNotifyInterval; }
    /** Milliseconds to defer join greetings after PostLogin; {@code 0} runs synchronously. */
    public long getJoinMessageDelayMs() { return joinMessageDelayMs; }
    public boolean isQueueEnabled() { return queueEnabled; }
    public List<String> getDisabledCommands() { return disabledCommands; }
    public String getServerName() { return serverName; }
    public String getDefaultServer() { return defaultServer; }
    public long getReconnectBackoffInitialMs() { return reconnectBackoffInitialMs; }
    public long getReconnectBackoffMaxMs() { return reconnectBackoffMaxMs; }
    public double getReconnectBackoffMultiplier() { return reconnectBackoffMultiplier; }

    // ---------------------------------------------------------------------- Storage config

    public Database.Settings getDatabaseSettings() {
        Database.Type type = Database.Type.from(config.getString(Route.from("storage", "type"), "h2"));
        String h2File = config.getString(Route.from("storage", "h2-file"), "auth");
        Path h2Path = dataDirectory.resolve(h2File.endsWith(".mv.db") ? h2File : h2File + ".mv.db");
        int poolSize = config.getInt(Route.from("storage", "pool-size"), 6);
        String host = config.getString(Route.from("storage", "mysql", "host"), "localhost");
        int port = config.getInt(Route.from("storage", "mysql", "port"), 3306);
        String database = config.getString(Route.from("storage", "mysql", "database"), "velocity_auth");
        String user = config.getString(Route.from("storage", "mysql", "user"), "velocity");
        String password = config.getString(Route.from("storage", "mysql", "password"), "");
        return new Database.Settings(type, h2Path, host, port, database, user, password, poolSize);
    }

    // ---------------------------------------------------------------------- Auth routes

    /**
     * Parse the {@code auth-routes} block into an {@link AuthRouteTable}. The {@code default}
     * route is mandatory and is used as the inheritance base for every other route - any
     * field missing on a named route is filled from the default recursively.
     */
    public AuthRouteTable getAuthRoutes() {
        Section routesSection = config.getSection(Route.from("auth-routes"));
        if (routesSection == null) {
            throw new IllegalStateException(
                    "Missing required 'auth-routes' block in config.yml. Delete the file to regenerate defaults.");
        }

        Section defaultSection = routesSection.getSection(Route.from(AuthRouteTable.DEFAULT_LABEL));
        if (defaultSection == null) {
            throw new IllegalStateException(
                    "Missing required 'auth-routes.default' block. This route is the inheritance base for every other route.");
        }

        AuthPolicy defaultPolicy = parsePolicy(AuthRouteTable.DEFAULT_LABEL, defaultSection, BUILTIN_DEFAULT_POLICY);
        AuthRoute defaultRoute = new AuthRoute(
                AuthRouteTable.DEFAULT_LABEL,
                stringList(defaultSection, "hostnames"),
                stringList(defaultSection, "servers"),
                defaultPolicy);

        List<AuthRoute> namedRoutes = new ArrayList<>();
        for (Object key : routesSection.getKeys()) {
            if (key == null) continue;
            String label = key.toString();
            if (AuthRouteTable.DEFAULT_LABEL.equalsIgnoreCase(label)) continue;
            Section routeSection = routesSection.getSection(Route.from(label));
            if (routeSection == null) continue;
            AuthPolicy policy = parsePolicy(label, routeSection, defaultPolicy);
            AuthRoute route = new AuthRoute(
                    label,
                    stringList(routeSection, "hostnames"),
                    stringList(routeSection, "servers"),
                    policy);
            namedRoutes.add(route);
        }

        logger.info("Loaded auth route 'default': " + describe(defaultPolicy));
        for (AuthRoute route : namedRoutes) {
            logger.info("Loaded auth route '" + route.label() + "': " + describe(route.policy())
                    + " hostnames=" + route.hostnames()
                    + " servers=" + route.servers());
        }

        return new AuthRouteTable(defaultRoute, namedRoutes);
    }

    /** Built-in fallback policy. Only used for the very first load when no default block exists
     *  in the user file and we haven't yet written it from the packaged resource. */
    private static final AuthPolicy BUILTIN_DEFAULT_POLICY = new AuthPolicy(
            new AuthPolicy.PremiumPolicy(false),
            new AuthPolicy.CrackedPolicy(true,
                    new AuthPolicy.GateSpec(AuthPolicy.GateLocation.LIMBO, true),
                    new AuthPolicy.GateSpec(AuthPolicy.GateLocation.LIMBO, true)),
            false,
            new AuthPolicy.MojangPolicy(true, true, true,
                    Duration.ofMinutes(30), 1500, AuthPolicy.MojangFallback.OFFLINE),
            new AuthPolicy.SessionPolicy(true, Duration.ofDays(7), true, true, true),
            new AuthPolicy.Argon2Policy(65536, 3, 2),
            new AuthPolicy.LimitsPolicy(5, Duration.ofSeconds(300), Duration.ofSeconds(90)),
            false,
            // When username-conflicts is omitted, legacyConflictsFromMojang derives the table;
            // enforce-premium=true is implemented by PreLoginGate's NO_MATCH → forceOnlineMode
            // path, not by offline rename on Mojang-owned names.
            new AuthPolicy.UsernameConflictPolicy(
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP)
    );

    private AuthPolicy parsePolicy(String routeLabel, Section section, AuthPolicy base) {
        AuthPolicy.PremiumPolicy premium = parsePremium(section.getSection("premium"), base.premium());
        AuthPolicy.CrackedPolicy cracked = parseCracked(section.getSection("cracked"), base.cracked());

        boolean allowTakeover = section.contains("allow-premium-takeover")
                ? section.getBoolean("allow-premium-takeover")
                : base.allowPremiumTakeover();
        boolean requireEmail = section.contains("require-email")
                ? section.getBoolean("require-email")
                : base.requireEmail();

        AuthPolicy.MojangPolicy mojang = parseMojang(section.getSection("mojang"), base.mojang());
        AuthPolicy.SessionPolicy sessionPolicy = parseSession(section.getSection("session"), base.session());
        AuthPolicy.Argon2Policy argon2 = parseArgon2(section.getSection("argon2"), base.argon2());
        AuthPolicy.LimitsPolicy limits = parseLimits(section.getSection("limits"), base.limits());

        AuthPolicy.UsernameConflictPolicy conflicts = parseUsernameConflicts(
                routeLabel, section, mojang, base.usernameConflicts());

        return new AuthPolicy(premium, cracked, allowTakeover, mojang, sessionPolicy, argon2,
                limits, requireEmail, conflicts);
    }

    /**
     * Parse the {@code username-conflicts} block. When the block is absent, synthesize
     * an equivalent table from the legacy {@code mojang.enforce-premium} /
     * {@code mojang.premium-name-protection} fields so upgrades are silent. When the
     * block is present we log once at INFO that legacy fields are being ignored.
     */
    private AuthPolicy.UsernameConflictPolicy parseUsernameConflicts(String routeLabel,
                                                                      Section routeSection,
                                                                      AuthPolicy.MojangPolicy mojang,
                                                                      AuthPolicy.UsernameConflictPolicy base) {
        Section block = routeSection.getSection("username-conflicts");
        if (block == null) {
            return legacyConflictsFromMojang(mojang, base);
        }

        Section mojangSection = routeSection.getSection("mojang");
        boolean legacyOverride = mojangSection != null
                && (mojangSection.contains("enforce-premium")
                    || mojangSection.contains("premium-name-protection"));
        if (legacyOverride) {
            logger.info("Route '" + routeLabel + "' has explicit username-conflicts; "
                    + "ignoring mojang.enforce-premium/premium-name-protection.");
        }

        AuthPolicy.ConflictAction registered = parseConflictAction(block, "when-registered-cracked",
                base.whenRegisteredCracked());
        AuthPolicy.ConflictAction premiumSeen = parseConflictAction(block, "when-premium-name-seen",
                base.whenPremiumNameSeen());
        AuthPolicy.ConflictAction anySeen = parseConflictAction(block, "when-any-name-seen",
                base.whenAnyNameSeen());
        AuthPolicy.ConflictAction mojangPremium = parseConflictAction(block, "when-mojang-premium",
                base.whenMojangPremium());

        return new AuthPolicy.UsernameConflictPolicy(registered, premiumSeen, anySeen, mojangPremium);
    }

    /**
     * Translate the old pair of booleans into the new rule table. Kept as a private
     * helper so the legacy mapping stays in one place and is trivially unit-testable.
     *
     * <ul>
     *     <li>{@code enforce-premium=true} → all conflict rules {@code skip}; Mojang-owned
     *         names are handled in {@link com.akselglyholt.velocityLimboHandler.auth.PreLoginGate}
     *         by promoting the connection to {@code forceOnlineMode()} (no offline rename).</li>
     *     <li>{@code enforce-premium=false, premium-name-protection=true} → deny when
     *         the submitted name already exists in the DB, otherwise admit the
     *         Mojang-owned name as-is.</li>
     *     <li>{@code enforce-premium=false, premium-name-protection=false} → admit
     *         everything.</li>
     * </ul>
     */
    public static AuthPolicy.UsernameConflictPolicy legacyConflictsFromMojang(AuthPolicy.MojangPolicy mojang,
                                                                               AuthPolicy.UsernameConflictPolicy base) {
        if (mojang.enforcePremium()) {
            return new AuthPolicy.UsernameConflictPolicy(
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP);
        }
        if (mojang.premiumNameProtection()) {
            return new AuthPolicy.UsernameConflictPolicy(
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.SKIP,
                    AuthPolicy.ConflictAction.DENY,
                    AuthPolicy.ConflictAction.ALLOW);
        }
        return new AuthPolicy.UsernameConflictPolicy(
                AuthPolicy.ConflictAction.SKIP,
                AuthPolicy.ConflictAction.SKIP,
                AuthPolicy.ConflictAction.SKIP,
                AuthPolicy.ConflictAction.ALLOW);
    }

    private static AuthPolicy.ConflictAction parseConflictAction(Section block, String key,
                                                                  AuthPolicy.ConflictAction fallback) {
        if (block == null || !block.contains(key)) return fallback;
        Object raw = block.get(key);
        if (raw instanceof Section sub) {
            String action = sub.getString("action");
            return action == null ? fallback : AuthPolicy.ConflictAction.from(action);
        }
        if (raw == null) return fallback;
        return AuthPolicy.ConflictAction.from(raw.toString());
    }

    private static AuthPolicy.PremiumPolicy parsePremium(Section section, AuthPolicy.PremiumPolicy base) {
        if (section == null) return base;
        boolean only = section.contains("only") ? section.getBoolean("only") : base.only();
        return new AuthPolicy.PremiumPolicy(only);
    }

    private static AuthPolicy.CrackedPolicy parseCracked(Section section, AuthPolicy.CrackedPolicy base) {
        if (section == null) return base;
        boolean enabled = section.contains("enabled") ? section.getBoolean("enabled") : base.enabled();
        AuthPolicy.GateSpec registered = parseGateSpec(section.getSection("registered"), base.registered());
        AuthPolicy.GateSpec unregistered = parseGateSpec(section.getSection("unregistered"), base.unregistered());
        return new AuthPolicy.CrackedPolicy(enabled, registered, unregistered);
    }

    private static AuthPolicy.GateSpec parseGateSpec(Section section, AuthPolicy.GateSpec base) {
        if (section == null) return base;
        AuthPolicy.GateLocation gate = section.contains("gate")
                ? AuthPolicy.GateLocation.from(section.getString("gate"))
                : base.gate();
        boolean required = section.contains("required")
                ? section.getBoolean("required")
                : base.required();
        return new AuthPolicy.GateSpec(gate, required);
    }

    private static AuthPolicy.MojangPolicy parseMojang(Section section, AuthPolicy.MojangPolicy base) {
        if (section == null) return base;
        boolean enabled = section.contains("enabled") ? section.getBoolean("enabled") : base.enabled();
        boolean enforcePremium = section.contains("enforce-premium")
                ? section.getBoolean("enforce-premium")
                : base.enforcePremium();
        boolean nameProtection = section.contains("premium-name-protection")
                ? section.getBoolean("premium-name-protection")
                : base.premiumNameProtection();
        Duration cacheDuration = section.contains("cache-minutes")
                ? Duration.ofMinutes(Math.max(1, section.getInt("cache-minutes")))
                : base.cacheDuration();
        int timeoutMs = section.contains("timeout-ms") ? section.getInt("timeout-ms") : base.timeoutMs();
        AuthPolicy.MojangFallback fallback = section.contains("fallback-on-error")
                ? AuthPolicy.MojangFallback.from(section.getString("fallback-on-error"))
                : base.fallback();
        return new AuthPolicy.MojangPolicy(enabled, enforcePremium, nameProtection,
                cacheDuration, timeoutMs, fallback);
    }

    private static AuthPolicy.SessionPolicy parseSession(Section section, AuthPolicy.SessionPolicy base) {
        if (section == null) return base;
        boolean enabled = section.contains("enabled") ? section.getBoolean("enabled") : base.enabled();
        Duration ttl = section.contains("ttl-days")
                ? Duration.ofDays(Math.max(1, section.getInt("ttl-days")))
                : base.ttl();
        boolean bindIp = section.contains("bind-ip") ? section.getBoolean("bind-ip") : base.bindIp();
        boolean useEaglerCookie = section.contains("use-eagler-cookie")
                ? section.getBoolean("use-eagler-cookie")
                : base.useEaglerCookie();
        boolean promptRememberMe = section.contains("prompt-remember-me")
                ? section.getBoolean("prompt-remember-me")
                : base.promptRememberMe();
        return new AuthPolicy.SessionPolicy(enabled, ttl, bindIp, useEaglerCookie, promptRememberMe);
    }

    private static AuthPolicy.Argon2Policy parseArgon2(Section section, AuthPolicy.Argon2Policy base) {
        if (section == null) return base;
        int memoryKb = section.contains("memory-kb") ? section.getInt("memory-kb") : base.memoryKb();
        int iterations = section.contains("iterations") ? section.getInt("iterations") : base.iterations();
        int parallelism = section.contains("parallelism") ? section.getInt("parallelism") : base.parallelism();
        return new AuthPolicy.Argon2Policy(memoryKb, iterations, parallelism);
    }

    private static AuthPolicy.LimitsPolicy parseLimits(Section section, AuthPolicy.LimitsPolicy base) {
        if (section == null) return base;
        int maxAttempts = section.contains("max-login-attempts")
                ? section.getInt("max-login-attempts")
                : base.maxLoginAttempts();
        Duration lockout = section.contains("lockout-seconds")
                ? Duration.ofSeconds(Math.max(0, section.getInt("lockout-seconds")))
                : base.lockoutDuration();
        Duration unauthKick = section.contains("unauth-kick-timeout")
                ? Duration.ofSeconds(Math.max(0, section.getInt("unauth-kick-timeout")))
                : base.unauthKickTimeout();
        return new AuthPolicy.LimitsPolicy(maxAttempts, lockout, unauthKick);
    }

    private static String describe(AuthPolicy policy) {
        if (policy.isPremiumOnly()) return "premium-only";
        if (policy.isCrackedDisabled()) return "disabled";
        return "registered=" + gateSpec(policy.cracked().registered())
                + " unregistered=" + gateSpec(policy.cracked().unregistered())
                + " enforce-premium=" + policy.mojang().enforcePremium();
    }

    private static String gateSpec(AuthPolicy.GateSpec spec) {
        return spec.gate().configKey() + (spec.required() ? "+required" : "+optional");
    }

    private static List<String> stringList(Section section, String key) {
        if (section == null || !section.contains(key)) return List.of();
        List<String> raw = section.getStringList(key);
        if (raw == null || raw.isEmpty()) return List.of();
        List<String> copy = new ArrayList<>(raw.size());
        for (String entry : raw) {
            if (entry == null || entry.isBlank()) continue;
            copy.add(entry.trim().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(copy);
    }

    public Map<String, String> getHostnameRoutes() {
        Map<String, String> out = new LinkedHashMap<>();
        Object raw = config.get(Route.from("routing", "hostnames"));
        if (raw instanceof Section section) {
            for (Object key : section.getKeys()) {
                if (key == null) continue;
                Object value = section.get(Route.from(key));
                if (value == null || value instanceof Section) continue;
                out.put(key.toString().toLowerCase(Locale.ROOT), value.toString());
            }
        } else if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                out.put(entry.getKey().toString().toLowerCase(Locale.ROOT), entry.getValue().toString());
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
