package com.akselglyholt.velocityLimboHandler.messages;

import dev.dejvokep.boostedyaml.YamlDocument;
import dev.dejvokep.boostedyaml.block.implementation.Section;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Optional;
import java.util.logging.Logger;

/**
 * Loads and resolves player-facing strings from {@code messages.yml}. Blank / missing keys are
 * silent for {@link #send}; {@link #disconnect} falls back to a provided {@link Component}.
 */
public final class Messages {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final YamlDocument root;
    private final Logger logger;

    public Messages(YamlDocument messageConfig, Logger logger) {
        this.root = messageConfig;
        this.logger = logger == null ? Logger.getLogger(Messages.class.getName()) : logger;
    }

    public static boolean isBlankMessage(String s) {
        return s == null || s.isBlank();
    }

    public String raw(String dottedKey) {
        if (dottedKey == null || dottedKey.isBlank()) {
            return "";
        }
        String[] parts = dottedKey.split("\\.");
        Section sec = root;
        for (int i = 0; i < parts.length - 1; i++) {
            Section next = sec.getSection(parts[i]);
            if (next == null) {
                logger.fine("Missing messages section for key '" + dottedKey + "' at '" + parts[i] + "'");
                return "";
            }
            sec = next;
        }
        String leaf = parts[parts.length - 1];
        String v = sec.getString(leaf);
        return v == null ? "" : v;
    }

    public boolean isSilent(String dottedKey) {
        return isBlankMessage(raw(dottedKey));
    }

    public Optional<Component> component(String dottedKey, TagResolver... resolvers) {
        String raw = raw(dottedKey);
        if (isBlankMessage(raw)) {
            return Optional.empty();
        }
        try {
            return Optional.of(parseResolved(raw, resolvers));
        } catch (Exception e) {
            logger.warning("Bad message for key '" + dottedKey + "': " + e.getMessage());
            return Optional.empty();
        }
    }

    public void send(Audience audience, String dottedKey, TagResolver... resolvers) {
        if (audience == null) return;
        component(dottedKey, resolvers).ifPresent(audience::sendMessage);
    }

    /**
     * Disconnect / deny paths must never use an empty reason. If the YAML key is blank, {@code fallback} is used.
     */
    public Component disconnect(Component fallback, String dottedKey, TagResolver... resolvers) {
        if (fallback == null) {
            fallback = Component.text("Disconnected.");
        }
        String raw = raw(dottedKey);
        if (isBlankMessage(raw)) {
            return fallback;
        }
        try {
            return parseResolved(raw, resolvers);
        } catch (Exception e) {
            logger.warning("Bad disconnect message for '" + dottedKey + "': " + e.getMessage());
            return fallback;
        }
    }

    /**
     * Parses a raw template string (not a YAML key) through the same {@code &} + MiniMessage pipeline.
     */
    public Component parseResolved(String raw, TagResolver... resolvers) {
        String translated = LegacyAmpersandTranslator.toMiniMessage(raw);
        TagResolver merged = resolvers.length == 0
                ? TagResolver.empty()
                : TagResolver.resolver(resolvers);
        return MINI_MESSAGE.deserialize(translated, merged);
    }

    public static TagResolver ph(String name, String value) {
        return Placeholder.parsed(name, value == null ? "" : value);
    }

    public static TagResolver ph(String name, int value) {
        return Placeholder.parsed(name, Integer.toString(value));
    }

    public static TagResolver ph(String name, long value) {
        return Placeholder.parsed(name, Long.toString(value));
    }

    public static TagResolver ph(String name, Component component) {
        return Placeholder.component(name, component == null ? Component.empty() : component);
    }

    public static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
