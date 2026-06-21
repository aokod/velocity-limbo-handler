package com.akselglyholt.velocityLimboHandler.auth;

import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Soft integration with EaglerXServer. All access is via reflection so this plugin still loads
 * on proxies that don't have EaglerXServer installed.
 *
 * The only capability we need is: "is this player an Eagler client, and if so, read their
 * persistent cookie (a stable per-client token we use for trusted-session binding)."
 */
public final class EaglerIntegration {
    private final ProxyServer proxy;
    private final Logger logger;
    private volatile boolean available;
    private volatile Object api;

    private final ConcurrentHashMap<Class<?>, Method> instanceCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Method> getPlayerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Method> isEaglerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Method> getChannelCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Field> playerChannelFieldCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Field> headerCookieFieldCache = new ConcurrentHashMap<>();
    private volatile Object pipelineDataKey;

    public EaglerIntegration(ProxyServer proxy, Logger logger) {
        this.proxy = proxy;
        this.logger = logger;
        detect();
    }

    public boolean isAvailable() {
        return available;
    }

    public boolean isEaglerPlayer(Player player) {
        if (!available || player == null) return false;
        try {
            Object handle = resolvePlayer(player);
            return handle != null;
        } catch (Exception exception) {
            logger.log(Level.FINE, "EaglerIntegration.isEaglerPlayer failed", exception);
            return false;
        }
    }

    /**
     * Returns the Eagler persistent cookie (opaque string), or empty if not an Eagler player
     * or no cookie is available.
     */
    public Optional<String> getCookie(Player player) {
        if (!available || player == null) return Optional.empty();
        try {
            Object pipelineData = pipelineDataFor(player);
            return readHeaderCookie(pipelineData, headerCookieFieldCache);
        } catch (Exception exception) {
            logger.log(Level.FINE, "EaglerIntegration.getCookie(Player) failed", exception);
            return Optional.empty();
        }
    }

    /**
     * Overwrites the UUID in EaglerXServer's Netty pipeline data so that it doesn't
     * undo the rename when the backend GameProfileRequestEvent executes.
     */
    public void rewriteEaglerUUID(InboundConnection connection, UUID newUuid) {
        if (!available || connection == null) return;
        try {
            Object pipelineData = pipelineDataFor(connection);
            if (pipelineData == null) return;
            Field uuidField = pipelineData.getClass().getField("uuid");
            uuidField.set(pipelineData, newUuid);
        } catch (Exception exception) {
            logger.log(Level.FINE, "EaglerIntegration.rewriteEaglerUUID failed", exception);
        }
    }

    public Optional<String> getCookie(InboundConnection connection) {
        if (!available || connection == null) return Optional.empty();
        try {
            Object pipelineData = pipelineDataFor(connection);
            return readHeaderCookie(pipelineData, headerCookieFieldCache);
        } catch (Exception exception) {
            logger.log(Level.FINE, "EaglerIntegration.getCookie(InboundConnection) failed", exception);
            return Optional.empty();
        }
    }

    static Optional<String> readHeaderCookie(Object source, ConcurrentMap<Class<?>, Field> cache) {
        if (source == null) return Optional.empty();
        Field field = cache.computeIfAbsent(source.getClass(), cls -> findField(cls, "headerCookie"));
        if (field == null) return Optional.empty();
        try {
            Object raw = field.get(source);
            if (raw == null) return Optional.empty();
            String value = raw.toString();
            if (value.isEmpty()) return Optional.empty();
            return Optional.of(value);
        } catch (IllegalAccessException exception) {
            return Optional.empty();
        }
    }

    private Object pipelineDataFor(InboundConnection connection) throws Exception {
        Method getChannel = getChannelCache.computeIfAbsent(connection.getClass(), cls -> {
            try {
                Method m = cls.getDeclaredMethod("getChannel");
                m.setAccessible(true);
                return m;
            } catch (Exception e) {
                return null;
            }
        });
        if (getChannel == null) return null;
        Object channel = getChannel.invoke(connection);
        return pipelineDataForChannel(channel);
    }

    private Object pipelineDataFor(Player player) throws Exception {
        Object handle = resolvePlayer(player);
        if (handle == null) return null;
        Field channelField = playerChannelFieldCache.computeIfAbsent(handle.getClass(),
                cls -> findField(cls, "channel"));
        if (channelField == null) return null;
        Object channel = channelField.get(handle);
        return pipelineDataForChannel(channel);
    }

    /** Walks {@code channel.attr(PipelineAttributes.pipelineData()).get()}. */
    private Object pipelineDataForChannel(Object channel) throws Exception {
        if (channel == null) return null;

        if (pipelineDataKey == null) {
            Class<?> pipelineAttributesClass = Class.forName("net.lax1dude.eaglercraft.backend.server.adapter.PipelineAttributes");
            Method pipelineDataMethod = pipelineAttributesClass.getDeclaredMethod("pipelineData");
            pipelineDataKey = pipelineDataMethod.invoke(null);
        }

        Class<?> channelClass = Class.forName("io.netty.channel.Channel");
        Class<?> attributeKeyClass = Class.forName("io.netty.util.AttributeKey");
        Method attrMethod = channelClass.getMethod("attr", attributeKeyClass);
        Object attribute = attrMethod.invoke(channel, pipelineDataKey);

        Method getMethod = attribute.getClass().getMethod("get");
        return getMethod.invoke(attribute);
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // walk up
            }
        }
        return null;
    }

    private Object resolvePlayer(Player player) throws Exception {
        if (api == null) return null;
        Method getPlayer = getPlayerCache.computeIfAbsent(api.getClass(),
                cls -> findMethod(cls, "getPlayer", Player.class));
        if (getPlayer == null) return null;
        return getPlayer.invoke(api, player);
    }

    private void detect() {
        if (proxy.getPluginManager().getPlugin("eaglerxserver").isEmpty()) {
            this.available = false;
            return;
        }
        try {
            Class<?> apiClass = Class.forName("net.lax1dude.eaglercraft.backend.server.api.velocity.EaglerXServerAPI");
            Method instance = instanceCache.computeIfAbsent(apiClass, cls -> findMethod(cls, "instance"));
            if (instance == null) {
                logger.info("EaglerXServer present but API instance() not found; integration disabled.");
                return;
            }
            this.api = instance.invoke(null);
            this.available = api != null;
            if (available) {
                logger.info("EaglerXServer detected. Eagler cookie integration enabled.");
            }
        } catch (ClassNotFoundException notFound) {
            this.available = false;
        } catch (Exception exception) {
            logger.log(Level.WARNING, "Failed to initialise EaglerXServer integration", exception);
            this.available = false;
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException exception) {
            return null;
        }
    }
}
