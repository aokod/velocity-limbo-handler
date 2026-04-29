package com.akselglyholt.velocityLimboHandler.misc;

import com.akselglyholt.velocityLimboHandler.VelocityLimboHandler;
import com.akselglyholt.velocityLimboHandler.messages.Messages;
import com.velocitypowered.api.proxy.Player;

/**
 * Replaces {@code [queue-position]} / {@code <queue_position>} in a raw template string.
 * For full parsing (including {@code &} codes), use {@link VelocityLimboHandler#getMessages()}.
 */
public class MessageFormatter {
    public static String formatMessage(String msg, Player player) {
        return formatMessage(msg, player, null);
    }

    public static String formatMessage(String msg, Player player, Integer queuePosition) {
        if (msg == null) {
            return "";
        }
        if (msg.contains("[queue-position]") || msg.contains("<queue_position>")) {
            int position = queuePosition != null
                    ? queuePosition
                    : VelocityLimboHandler.getPlayerManager().getQueuePosition(player);

            msg = msg.replace("[queue-position]", Integer.toString(position))
                    .replace("<queue_position>", Integer.toString(position));
        }

        return msg;
    }

    /**
     * Parses a formatted template through the same {@link Messages} pipeline as {@code messages.yml}
     * (legacy {@code &} codes + MiniMessage + placeholders).
     */
    public static net.kyori.adventure.text.Component formatToComponent(String msg, Player player, Integer queuePosition) {
        String formatted = formatMessage(msg, player, queuePosition);
        Messages messages = VelocityLimboHandler.getInstance() != null
                ? VelocityLimboHandler.getConfigManager().getMessages()
                : null;
        if (messages != null) {
            return messages.parseResolved(formatted);
        }
        return net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize(com.akselglyholt.velocityLimboHandler.messages.LegacyAmpersandTranslator.toMiniMessage(formatted));
    }
}
