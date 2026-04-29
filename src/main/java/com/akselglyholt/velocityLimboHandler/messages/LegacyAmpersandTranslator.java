package com.akselglyholt.velocityLimboHandler.messages;

import java.util.Locale;

/**
 * Converts legacy Minecraft {@code &} color / format codes into MiniMessage tags so a single
 * {@link net.kyori.adventure.text.minimessage.MiniMessage} parse pass can render the result.
 *
 * <p>Also rewrites the historical {@code [queue-position]} placeholder to {@code <queue_position>}
 * for config compatibility.
 */
public final class LegacyAmpersandTranslator {

    private LegacyAmpersandTranslator() {}

    public static String toMiniMessage(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String s = input.replace("[queue-position]", "<queue_position>");
        StringBuilder out = new StringBuilder(s.length() + 16);
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                if (n == '&') {
                    out.append('&');
                    i += 2;
                    continue;
                }
                String tag = mapCode(n);
                if (tag != null) {
                    out.append(tag);
                    i += 2;
                    continue;
                }
                if (n == '#' && i + 7 < s.length()) {
                    String hex = s.substring(i + 2, i + 8);
                    if (isHex6(hex)) {
                        out.append("<#").append(hex.toLowerCase(Locale.ROOT)).append('>');
                        i += 8;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean isHex6(String hex) {
        if (hex.length() != 6) return false;
        for (int j = 0; j < 6; j++) {
            char h = hex.charAt(j);
            if ((h < '0' || h > '9') && (h < 'a' || h > 'f') && (h < 'A' || h > 'F')) {
                return false;
            }
        }
        return true;
    }

    /** @return MiniMessage tag or null if not a recognized legacy code (caller keeps raw {@code &}). */
    private static String mapCode(char code) {
        return switch (Character.toLowerCase(code)) {
            case '0' -> "<black>";
            case '1' -> "<dark_blue>";
            case '2' -> "<dark_green>";
            case '3' -> "<dark_aqua>";
            case '4' -> "<dark_red>";
            case '5' -> "<dark_purple>";
            case '6' -> "<gold>";
            case '7' -> "<gray>";
            case '8' -> "<dark_gray>";
            case '9' -> "<blue>";
            case 'a' -> "<green>";
            case 'b' -> "<aqua>";
            case 'c' -> "<red>";
            case 'd' -> "<light_purple>";
            case 'e' -> "<yellow>";
            case 'f' -> "<white>";
            case 'k' -> "<obfuscated>";
            case 'l' -> "<bold>";
            case 'm' -> "<strikethrough>";
            case 'n' -> "<underlined>";
            case 'o' -> "<italic>";
            case 'r' -> "<reset>";
            default -> null;
        };
    }
}
