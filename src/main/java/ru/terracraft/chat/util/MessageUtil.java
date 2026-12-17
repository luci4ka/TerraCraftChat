package ru.terracraft.chat.util;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.manager.SocialSpyManager;
import ru.terracraft.chat.moderation.ChatModerator;

public final class MessageUtil {

    private MessageUtil() {}

    public static void send(Audience audience, String key, ComponentLike... args) {
        audience.sendMessage(Component.translatable(key, args));
    }

    public static void sendPrefixed(Audience audience, String key, ComponentLike... args) {
        Component prefix = Component.translatable("chat.prefix");
        Component message = Component.translatable(key, args);
        audience.sendMessage(prefix.append(message));
    }

    /**
     * Проверка переключателя модуля для команд: если модуль выключен,
     * отвечает {@code chat.module-disabled} и возвращает {@code false}.
     */
    public static boolean requireModule(Audience audience, boolean enabled) {
        if (enabled) return true;
        if (audience != null) {
            sendPrefixed(audience, "chat.module-disabled");
        }
        return false;
    }

    /**
     * Сообщает игроку причину блокировки сообщения (можно вызывать из async-
     * потока — отправка уйдёт в main).
     */
    public static void notifyBlocked(TerraCraftChatPlugin plugin, Player player,
                                     ChatModerator.Outcome.Blocked blocked) {
        if (player == null || blocked == null) return;
        Tasks.sync(plugin, () -> {
            if (!player.isOnline()) return;
            switch (blocked.reason()) {
                case COOLDOWN -> send(player, "chat.cooldown",
                        Argument.string("seconds", String.valueOf(blocked.cooldownRemaining())));
                case DUPLICATE -> send(player, "chat.duplicate");
                case FLOOD -> send(player, "chat.flood");
                case SIMILAR -> send(player, "chat.similar");
                case SWEAR_BLOCK -> send(player, "chat.swear");
                case ADVERTISEMENT -> send(player, "chat.anti-ad");
                case CRASH -> send(player, "chat.crash");
                default -> { }
            }
        });
    }

    /**
     * Отправляет копию ЛС всем, у кого включён соц-шпион.
     * Проверяет право terracraftchat.socialspy — на случай, если флаг включён,
     * а право отозвали.
     */
    public static void notifySocialSpy(TerraCraftChatPlugin plugin,
                                       String type,
                                       Player sender,
                                       Player receiver,
                                       String message) {
        if (!plugin.getChatConfig().modules().socialSpy()
                || !plugin.getChatConfig().socialSpy().enabled()) {
            return;
        }

        SocialSpyManager spy = plugin.getSocialSpyManager();
        if (spy.getAll().isEmpty()) {
            return;
        }

        Component spyMessage = plugin.getChatFormatter()
                .formatSocialSpy(type, sender, receiver, message);

        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!spy.isEnabled(viewer)) continue;
            if (!viewer.hasPermission("terracraftchat.socialspy")) continue;
            if (viewer.equals(sender) || viewer.equals(receiver)) continue;

            viewer.sendMessage(spyMessage);
        }
    }
}