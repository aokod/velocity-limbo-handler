package com.akselglyholt.velocityLimboHandler.storage;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

final class PlayerConnectionState {
    record BackoffEntry(int attempts, long nextRetryAtMs) {}

    private final Map<UUID, String> playerData = new ConcurrentHashMap<>();
    private final Set<UUID> connectingPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> playerConnectionIssues = new ConcurrentHashMap<>();
    private final Map<UUID, BackoffEntry> backoff = new ConcurrentHashMap<>();

    void registerPlayer(UUID playerId, String serverName) {
        playerData.put(playerId, serverName);
    }

    Optional<String> getRegisteredServer(UUID playerId) {
        return Optional.ofNullable(playerData.get(playerId));
    }

    boolean isRegistered(UUID playerId) {
        return playerData.containsKey(playerId);
    }

    void removePlayerState(UUID playerId) {
        playerData.remove(playerId);
        connectingPlayers.remove(playerId);
        playerConnectionIssues.remove(playerId);
        backoff.remove(playerId);
    }

    boolean isConnecting(UUID playerId) {
        return connectingPlayers.contains(playerId);
    }

    void setConnecting(UUID playerId, boolean connecting) {
        if (connecting) {
            connectingPlayers.add(playerId);
            return;
        }

        connectingPlayers.remove(playerId);
    }

    void addConnectionIssue(UUID playerId, String issue) {
        playerConnectionIssues.put(playerId, issue);
    }

    boolean hasConnectionIssue(UUID playerId) {
        return playerConnectionIssues.containsKey(playerId);
    }

    String getConnectionIssue(UUID playerId) {
        return playerConnectionIssues.get(playerId);
    }

    void removeConnectionIssue(UUID playerId) {
        playerConnectionIssues.remove(playerId);
    }

    void recordReconnectFailure(UUID playerId, long nowMs, long initialMs, long maxMs, double multiplier) {
        backoff.compute(playerId, (id, existing) -> {
            int attempts = existing == null ? 1 : existing.attempts() + 1;
            double raw = initialMs * Math.pow(multiplier, attempts - 1);
            long delay = (long) Math.min((double) maxMs, raw);
            if (delay < initialMs) {
                delay = initialMs;
            }
            return new BackoffEntry(attempts, nowMs + delay);
        });
    }

    boolean isInBackoff(UUID playerId, long nowMs) {
        BackoffEntry entry = backoff.get(playerId);
        return entry != null && nowMs < entry.nextRetryAtMs();
    }

    void clearBackoff(UUID playerId) {
        backoff.remove(playerId);
    }

    int getBackoffAttempts(UUID playerId) {
        BackoffEntry entry = backoff.get(playerId);
        return entry == null ? 0 : entry.attempts();
    }

    long getBackoffNextRetryAtMs(UUID playerId) {
        BackoffEntry entry = backoff.get(playerId);
        return entry == null ? -1L : entry.nextRetryAtMs();
    }

    void pruneInactivePlayers(Predicate<UUID> inactiveOrMissing) {
        playerData.keySet().removeIf(inactiveOrMissing);
        connectingPlayers.removeIf(inactiveOrMissing);
        playerConnectionIssues.keySet().removeIf(inactiveOrMissing);
        backoff.keySet().removeIf(inactiveOrMissing);
    }
}
