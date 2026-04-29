package com.akselglyholt.velocityLimboHandler.auth;

import com.akselglyholt.velocityLimboHandler.storage.AccountRepository;

import java.security.SecureRandom;
import java.util.List;
import java.util.function.Predicate;

/**
 * Generates Xbox-style, human-readable gamertags. Usernames stay inside the 16-char MC limit
 * and are verified unique against the account DB (and any runtime predicate for transient collisions).
 */
public final class GamertagGenerator {
    private static final List<String> ADJECTIVES = List.of(
            "Brisk", "Calm", "Cosmic", "Crimson", "Dapper", "Daring", "Dusty", "Eager",
            "Feral", "Fleet", "Gentle", "Glacial", "Gleaming", "Grumpy", "Happy", "Hazy",
            "Honest", "Jolly", "Keen", "Lively", "Lucid", "Lunar", "Lunar", "Mellow",
            "Mighty", "Misty", "Noble", "Orbital", "Placid", "Polar", "Rapid", "Rosy",
            "Rustic", "Sable", "Silent", "Silken", "Silver", "Smooth", "Solar", "Spry",
            "Stout", "Sunny", "Swift", "Tame", "Tidy", "Valiant", "Velvet", "Witty"
    );

    private static final List<String> NOUNS = List.of(
            "Badger", "Beaver", "Bison", "Bobcat", "Cardinal", "Cobra", "Comet", "Crane",
            "Dolphin", "Eagle", "Falcon", "Fawn", "Fox", "Gazelle", "Glider", "Hawk",
            "Heron", "Hornet", "Husky", "Jaguar", "Kestrel", "Koala", "Lemur", "Lynx",
            "Marmot", "Mink", "Moose", "Nova", "Ocelot", "Orca", "Otter", "Owl",
            "Panda", "Panther", "Pelican", "Pheasant", "Puma", "Raven", "Rhino", "Sparrow",
            "Stag", "Stallion", "Stork", "Swan", "Tiger", "Viper", "Walrus", "Wolf"
    );

    private final AccountRepository repository;
    private final SecureRandom random = new SecureRandom();

    public GamertagGenerator(AccountRepository repository) {
        this.repository = repository;
    }

    public String generateUnique(Predicate<String> transientCollision) {
        for (int attempt = 0; attempt < 32; attempt++) {
            String adjective = ADJECTIVES.get(random.nextInt(ADJECTIVES.size()));
            String noun = NOUNS.get(random.nextInt(NOUNS.size()));
            int suffix = random.nextInt(10_000);
            String candidate = adjective + noun + String.format("%04d", suffix);
            if (candidate.length() > ValidationRules.MAX_USERNAME_LENGTH) {
                candidate = candidate.substring(0, ValidationRules.MAX_USERNAME_LENGTH);
            }
            if (!ValidationRules.isValidUsername(candidate)) {
                continue;
            }
            if (repository.usernameExists(candidate)) {
                continue;
            }
            if (repository.isReserved(candidate.toLowerCase())) {
                continue;
            }
            if (transientCollision != null && transientCollision.test(candidate)) {
                continue;
            }
            return candidate;
        }
        // Fallback: base32-ish stamp that is guaranteed to be valid (and very unlikely to collide).
        long stamp = System.nanoTime() & 0xFFFFFF;
        return "Guest" + Long.toString(stamp, 36).toUpperCase();
    }
}
