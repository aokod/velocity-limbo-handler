package com.akselglyholt.velocityLimboHandler.auth;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Looks up Minecraft usernames against Mojang's public profile API to identify premium names.
 *
 * <p>Strategy:
 * <pre>
 *   GET https://api.mojang.com/users/profiles/minecraft/{name}
 *     - 200 + body  -&gt; premium, parse UUID
 *     - 204 / 404   -&gt; not premium
 *     - anything else -&gt; treat as transient error
 * </pre>
 *
 * <p>This class is a pure HTTP oracle: it reports what Mojang says about a name and
 * caches the answer. Policy decisions (whether to consult it at all, how to treat
 * errors, whether to enforce premium on a given route) live in {@link PreLoginGate}
 * and {@link AuthPolicy}.
 */
public final class MojangLookup {
    public record Profile(UUID uuid, String name) {}

    public record Result(boolean premium, Optional<Profile> profile, boolean errored) {
        public static Result premium(Profile profile) {
            return new Result(true, Optional.of(profile), false);
        }
        public static Result cracked() {
            return new Result(false, Optional.empty(), false);
        }
        public static Result error() {
            return new Result(false, Optional.empty(), true);
        }
    }

    private final HttpClient httpClient;
    private final Cache<String, Result> cache;
    private final int timeoutMs;
    private final Logger logger;

    public MojangLookup(Duration cacheDuration, int timeoutMs, Logger logger) {
        this.timeoutMs = Math.max(250, timeoutMs);
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(cacheDuration == null ? Duration.ofMinutes(30) : cacheDuration)
                .maximumSize(5_000)
                .build();
    }

    public Result lookup(String username) {
        if (username == null || username.isEmpty()) {
            return Result.cracked();
        }
        String key = username.toLowerCase();
        Result cached = cache.getIfPresent(key);
        if (cached != null) return cached;

        Result fresh = performLookup(username);
        if (!fresh.errored()) {
            cache.put(key, fresh);
        }
        return fresh;
    }

    private Result performLookup(String username) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + username))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("User-Agent", "velocity-limbo-handler")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status == 204 || status == 404) {
                return Result.cracked();
            }
            if (status != 200) {
                logger.fine("Mojang lookup returned status " + status + " for " + username);
                return Result.error();
            }
            String body = response.body();
            if (body == null || body.isEmpty()) return Result.cracked();
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) return Result.error();
            JsonObject object = parsed.getAsJsonObject();
            if (!object.has("id") || !object.has("name")) return Result.error();
            String name = object.get("name").getAsString();
            UUID uuid = parseUndashedUuid(object.get("id").getAsString());
            return Result.premium(new Profile(uuid, name));
        } catch (Exception exception) {
            logger.log(Level.FINE, "Mojang lookup failed for " + username, exception);
            return Result.error();
        }
    }

    public static UUID parseUndashedUuid(String raw) {
        if (raw.contains("-")) {
            return UUID.fromString(raw);
        }
        StringBuilder dashed = new StringBuilder(36);
        dashed.append(raw, 0, 8).append('-');
        dashed.append(raw, 8, 12).append('-');
        dashed.append(raw, 12, 16).append('-');
        dashed.append(raw, 16, 20).append('-');
        dashed.append(raw, 20, 32);
        return UUID.fromString(dashed.toString());
    }
}
