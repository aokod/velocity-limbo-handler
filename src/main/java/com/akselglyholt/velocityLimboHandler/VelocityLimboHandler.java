package com.akselglyholt.velocityLimboHandler;

import com.akselglyholt.velocityLimboHandler.auth.AccountService;
import com.akselglyholt.velocityLimboHandler.auth.AuthManager;
import com.akselglyholt.velocityLimboHandler.auth.AuthPolicy;
import com.akselglyholt.velocityLimboHandler.auth.AuthRouteTable;
import com.akselglyholt.velocityLimboHandler.auth.EaglerIntegration;
import com.akselglyholt.velocityLimboHandler.auth.SourceGamertagGenerator;
import com.akselglyholt.velocityLimboHandler.auth.GamertagGenerator;
import com.akselglyholt.velocityLimboHandler.auth.MojangLookup;
import com.akselglyholt.velocityLimboHandler.auth.PreLoginGate;
import com.akselglyholt.velocityLimboHandler.auth.SessionManager;
import com.akselglyholt.velocityLimboHandler.auth.TotpService;
import com.akselglyholt.velocityLimboHandler.auth.commands.AuthCommandContext;
import com.akselglyholt.velocityLimboHandler.auth.commands.ChangePasswordCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.EmailCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.LoginCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.LogoutCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.RegisterCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.RememberCommand;
import com.akselglyholt.velocityLimboHandler.auth.commands.TwoFactorCommand;
import com.akselglyholt.velocityLimboHandler.commands.CommandBlockRule;
import com.akselglyholt.velocityLimboHandler.commands.CommandBlocker;
import com.akselglyholt.velocityLimboHandler.commands.VlhAdminCommand;
import com.akselglyholt.velocityLimboHandler.config.ConfigManager;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.akselglyholt.velocityLimboHandler.listeners.CommandExecuteEventListener;
import com.akselglyholt.velocityLimboHandler.listeners.ConnectionListener;
import com.akselglyholt.velocityLimboHandler.managers.ReconnectHandler;
import com.akselglyholt.velocityLimboHandler.managers.RouteResolver;
import com.akselglyholt.velocityLimboHandler.misc.InMemoryReconnectBlocker;
import com.akselglyholt.velocityLimboHandler.misc.ReconnectBlocker;
import com.akselglyholt.velocityLimboHandler.misc.Utility;
import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;
import com.akselglyholt.velocityLimboHandler.storage.Database;
import com.akselglyholt.velocityLimboHandler.storage.PlayerManager;
import com.akselglyholt.velocityLimboHandler.tasks.QueueNotifierTask;
import com.akselglyholt.velocityLimboHandler.tasks.ReconnectionTask;
import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.dejvokep.boostedyaml.YamlDocument;
import org.bstats.charts.SingleLineChart;
import org.bstats.velocity.Metrics;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

@Plugin(
        id = "velocity-limbo-handler",
        name = "VelocityLimboHandler",
        authors = "Aksel Glyholt",
        version = VersionInfo.VERSION,
        dependencies = {
                @Dependency(id = "maintenance", optional = true),
                @Dependency(id = "eaglerxserver", optional = true)
        }
)
public class VelocityLimboHandler {
    private static VelocityLimboHandler instance;
    private static ProxyServer proxyServer;
    private static final Logger logger = Logger.getLogger("Limbo Handler");
    private static RegisteredServer limboServer;
    private static RegisteredServer directConnectServer;

    private static PlayerManager playerManager;
    private static CommandBlocker commandBlocker;
    private static ReconnectBlocker reconnectBlocker;
    private static AuthManager authManager;
    private static AccountService accountService;
    private static RouteResolver routeResolver;

    private ConfigManager configManager;
    private Database database;
    private AccountRepository accountRepository;
    private SessionManager sessionManager;
    private MojangLookup mojangLookup;
    private TotpService totpService;
    private GamertagGenerator gamertagGenerator;
    private SourceGamertagGenerator sourceGamertagGenerator;
    private EaglerIntegration eaglerIntegration;
    private PreLoginGate preLoginGate;
    private AuthCommandContext authCommandContext;
    private VlhAdminCommand vlhAdminCommand;
    private ReconnectHandler reconnectHandler;
    private ScheduledTask reconnectionTask;
    private ScheduledTask queueNotifierTask;
    private ScheduledTask sessionPruneTask;

    private static boolean maintenancePluginPresent = false;
    private static Object maintenanceAPI = null;

    private final Metrics.Factory metricsFactory;

    private @Nullable Metrics bstatsMetrics = null;

    @Inject
    public VelocityLimboHandler(ProxyServer server, @DataDirectory Path dataDirectory, Metrics.Factory metricsFactoryInstance) {
        proxyServer = server;
        instance = this;
        metricsFactory = metricsFactoryInstance;

        configManager = new ConfigManager(dataDirectory, logger);
        try {
            configManager.load();
        } catch (IOException e) {
            logger.severe("Something went wrong while trying to update/create config: " + e);
            logger.severe("Plugin will now shut down!");
            Optional<PluginContainer> container = proxyServer.getPluginManager().getPlugin("velocity-limbo-handler");
            container.ifPresent(pluginContainer -> pluginContainer.getExecutorService().shutdown());
        }

        playerManager = new PlayerManager();
        commandBlocker = new CommandBlocker();
        reconnectBlocker = new InMemoryReconnectBlocker();

        initializeMaintenanceIntegration();
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) {
        int pluginId = 26682;
        bstatsMetrics = metricsFactory.make(this, pluginId);
        bstatsMetrics.addCustomChart(new SingleLineChart("players_in_limbo", (Callable<Integer>) () ->
                limboServer != null ? limboServer.getPlayersConnected().size() : 0));

        logger.info("Loading VelocityLimboHandler + Auth!");

        AuthRouteTable authRoutes = configManager.getAuthRoutes();
        AuthPolicy defaultPolicy = authRoutes.defaultPolicy();

        try {
            this.database = new Database(configManager.getDatabaseSettings(), logger);
        } catch (RuntimeException exception) {
            logger.severe("Failed to initialise auth database: " + exception.getMessage());
            return;
        }
        this.accountRepository = new AccountRepository(database);
        accountService = new AccountService(accountRepository, defaultPolicy);
        this.sessionManager = new SessionManager(accountRepository);
        this.totpService = new TotpService();
        this.gamertagGenerator = new GamertagGenerator(accountRepository);
        this.sourceGamertagGenerator = new SourceGamertagGenerator(
                accountRepository, gamertagGenerator);
        // Mojang HTTP client uses the default route's cache/timeout; per-route gates
        // (enabled, enforce-premium, fallback) are applied inside PreLoginGate.
        this.mojangLookup = new MojangLookup(defaultPolicy.mojang().cacheDuration(),
                defaultPolicy.mojang().timeoutMs(), logger);
        this.eaglerIntegration = new EaglerIntegration(proxyServer, logger);
        this.preLoginGate = new PreLoginGate(accountRepository, accountService, mojangLookup,
                gamertagGenerator, sourceGamertagGenerator, authRoutes,
                configManager.getHostnameRoutes(), proxyServer,
                eaglerIntegration, configManager.getMessages(), logger);

        authManager = new AuthManager(this, proxyServer, reconnectBlocker, accountService, sessionManager,
                preLoginGate, totpService, gamertagGenerator, eaglerIntegration, authRoutes,
                configManager.getJoinMessageDelayMs(), configManager.getMessages(), logger);

        EventManager eventManger = proxyServer.getEventManager();

        String limboName = configManager.getLimboName();
        String directConnectName = configManager.getDirectConnectServerName();
        limboServer = Utility.getServerByName(limboName);
        directConnectServer = Utility.getServerByName(directConnectName);

        routeResolver = new RouteResolver(proxyServer, accountService, configManager.getHostnameRoutes(),
                configManager.getDefaultServer());

        if (limboServer == null || directConnectServer == null) {
            logger.severe("Limbo or direct-connect server could not be resolved. Auth is active but queue logic is disabled.");
        }

        authManager.setPostAuthHook(player -> {
            if (limboServer == null) {
                return;
            }
            RegisteredServer target = routeResolver.resolve(player, null);
            if (target == null) {
                return;
            }
            Optional<RegisteredServer> current = player.getCurrentServer().map(ServerConnection::getServer);
            if (current.isPresent() && Utility.doServerNamesMatch(current.get(), target)) {
                return;
            }
            playerManager.addPlayer(player, target);
        });

        reconnectHandler = new ReconnectHandler(playerManager, authManager, configManager, logger);

        eventManger.register(this, new ConnectionListener());
        eventManger.register(this, new CommandExecuteEventListener(commandBlocker, configManager, authManager));

        registerCommands();

        logger.info("Queue Enabled: " + configManager.isQueueEnabled());

        if (limboName != null) {
            List<String> disabledCommands = configManager.getDisabledCommands();
            for (String cmd : disabledCommands) {
                commandBlocker.blockCommand(cmd, CommandBlockRule.onServer(limboName));
            }
        }

        reloadTasks();
    }

    private void registerCommands() {
        CommandManager commandManager = proxyServer.getCommandManager();
        this.authCommandContext = new AuthCommandContext(authManager, limboServer, configManager.getMessages());
        this.vlhAdminCommand = new VlhAdminCommand(configManager.getMessages());

        commandManager.register(commandManager.metaBuilder("vlh").plugin(this).build(), vlhAdminCommand);
        commandManager.register(commandManager.metaBuilder("register").aliases("reg").plugin(this).build(),
                new RegisterCommand(authCommandContext));
        commandManager.register(commandManager.metaBuilder("login").aliases("l").plugin(this).build(),
                new LoginCommand(authCommandContext));
        commandManager.register(commandManager.metaBuilder("logout").plugin(this).build(),
                new LogoutCommand(authCommandContext));
        commandManager.register(commandManager.metaBuilder("changepassword").aliases("changepw", "passwd").plugin(this).build(),
                new ChangePasswordCommand(authCommandContext));
        commandManager.register(commandManager.metaBuilder("email").plugin(this).build(),
                new EmailCommand(authCommandContext));
        commandManager.register(commandManager.metaBuilder("2fa").aliases("totp").plugin(this).build(),
                new TwoFactorCommand(authCommandContext, configManager.getServerName()));
        commandManager.register(commandManager.metaBuilder("remember").plugin(this).build(),
                new RememberCommand(authCommandContext));
    }

    /**
     * Pushes freshly loaded {@link Messages} and join timing into components that cache references,
     * so {@code /vlh reload} picks up {@code messages.yml} without a proxy restart.
     */
    public void applyReloadedMessagesFromConfig() {
        Messages m = configManager.getMessages();
        if (authManager != null) {
            authManager.setMessages(m);
            authManager.setJoinMessageDelayMs(configManager.getJoinMessageDelayMs());
        }
        if (preLoginGate != null) {
            preLoginGate.setMessages(m);
        }
        if (authCommandContext != null) {
            authCommandContext.setMessages(m);
        }
        if (vlhAdminCommand != null) {
            vlhAdminCommand.setMessages(m);
        }
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (reconnectionTask != null) reconnectionTask.cancel();
        if (queueNotifierTask != null) queueNotifierTask.cancel();
        if (sessionPruneTask != null) sessionPruneTask.cancel();
        if (authManager != null) authManager.close();
        if (database != null) database.close();
        if (bstatsMetrics != null) bstatsMetrics.shutdown();
    }

    public synchronized void reloadTasks() {
        if (reconnectionTask != null) {
            reconnectionTask.cancel();
            reconnectionTask = null;
        }

        if (queueNotifierTask != null) {
            queueNotifierTask.cancel();
            queueNotifierTask = null;
        }

        if (sessionPruneTask != null) {
            sessionPruneTask.cancel();
            sessionPruneTask = null;
        }

        String limboName = configManager.getLimboName();
        String directConnectName = configManager.getDirectConnectServerName();

        limboServer = Utility.getServerByName(limboName);
        directConnectServer = Utility.getServerByName(directConnectName);

        if (limboServer == null || directConnectServer == null) {
            logger.warning("Skipping task scheduling: limbo or direct connect server is missing.");
            return;
        }

        reconnectionTask = proxyServer.getScheduler()
                .buildTask(this, new ReconnectionTask(proxyServer, limboServer, playerManager, authManager, configManager, reconnectHandler))
                .repeat(configManager.getTaskInterval(), TimeUnit.MILLISECONDS)
                .schedule();

        queueNotifierTask = proxyServer.getScheduler()
                .buildTask(this, new QueueNotifierTask(limboServer, playerManager, configManager))
                .repeat(configManager.getQueueNotifyInterval(), TimeUnit.SECONDS)
                .schedule();

        if (sessionManager != null) {
            sessionPruneTask = proxyServer.getScheduler()
                    .buildTask(this, () -> {
                        try {
                            int removed = sessionManager.pruneExpiredSessions();
                            if (removed > 0) {
                                logger.fine("Pruned " + removed + " expired trusted sessions.");
                            }
                        } catch (Exception exception) {
                            logger.warning("Session pruning failed: " + exception.getMessage());
                        }
                    })
                    .repeat(30, TimeUnit.MINUTES)
                    .schedule();
        }
    }

    private void initializeMaintenanceIntegration() {
        Optional<PluginContainer> maintenancePlugin = proxyServer.getPluginManager().getPlugin("maintenance");
        if (maintenancePlugin.isPresent()) {
            try {
                Class<?> providerClass = Class.forName("eu.kennytv.maintenance.api.MaintenanceProvider");
                maintenanceAPI = providerClass.getMethod("get").invoke(null);
                maintenancePluginPresent = true;
                logger.info("Maintenance plugin detected and integrated successfully.");
            } catch (Exception e) {
                logger.warning("Failed to integrate with Maintenance plugin: " + e.getMessage());
                maintenancePluginPresent = false;
                maintenanceAPI = null;
            }
        } else {
            logger.info("Maintenance plugin not detected - maintenance checks disabled.");
        }
    }

    public static boolean hasMaintenancePlugin() {
        return maintenancePluginPresent;
    }

    public static Object getMaintenanceAPI() {
        return maintenanceAPI;
    }

    public static RegisteredServer getLimboServer() {
        return limboServer;
    }

    public static RegisteredServer getDirectConnectServer() {
        return directConnectServer;
    }

    public static ProxyServer getProxyServer() {
        return proxyServer;
    }

    public static Logger getLogger() {
        return logger;
    }

    public static PlayerManager getPlayerManager() {
        return playerManager;
    }

    public static YamlDocument getMessageConfig() {
        return instance.configManager.getMessageConfig();
    }

    public static Messages getMessages() {
        return instance.configManager.getMessages();
    }

    public static AuthManager getAuthManager() {
        return authManager;
    }

    public static AccountService getAccountService() {
        return accountService;
    }

    public static RouteResolver getRouteResolver() {
        return routeResolver;
    }

    public static ConfigManager getConfigManager() {
        return instance.configManager;
    }

    public static boolean isQueueEnabled() {
        return instance.configManager.isQueueEnabled();
    }

    public static VelocityLimboHandler getInstance() {
        return instance;
    }

    public static ReconnectBlocker getReconnectBlocker() {
        return reconnectBlocker;
    }
}
