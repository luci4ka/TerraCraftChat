package ru.terracraft.chat.integration;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.config.ChatConfig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

public class AutoBroadcast {

    private static final String KEY_PREFIX = "@key:";
    private static final Pattern LEGACY_CODE = Pattern.compile("&[0-9a-fk-orA-FK-OR]");
    private static final Pattern TRANSLATION_KEY =
            Pattern.compile("[a-z0-9_]+(\\.[a-z0-9_]+)+");

    private final TerraCraftChatPlugin plugin;
    private volatile ChatConfig config;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private final LegacyComponentSerializer legacySerializer =
            LegacyComponentSerializer.legacyAmpersand().toBuilder()
                    .hexColors()
                    .build();

    private final Deque<String> queue = new ArrayDeque<>();
    private final Object queueLock = new Object();
    private ScheduledTask task;

    public AutoBroadcast(TerraCraftChatPlugin plugin, ChatConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void start() {
        if (!config.modules().autobroadcast()) return;
        List<String> messages = config.autobroadcast().messages();
        if (messages.isEmpty()) return;
        if (task != null && !task.isCancelled()) return;

        rebuildQueue();

        int intervalTicks = Math.max(1, config.autobroadcast().interval()) * 20;

        task = plugin.getServer().getGlobalRegionScheduler()
                .runAtFixedRate(plugin, scheduled -> broadcastNext(), intervalTicks, intervalTicks);

        plugin.getLogger().info("AutoBroadcast запущен (" + messages.size()
                + " сообщений, интервал " + config.autobroadcast().interval() + " сек).");
    }

    public void stop() {
        ScheduledTask current = task;
        if (current != null) {
            current.cancel();
            task = null;
        }
    }

    public void reload(ChatConfig newConfig) {
        this.config = newConfig;
        stop();
        start();
    }

    private void rebuildQueue() {
        List<String> shuffled = new ArrayList<>(config.autobroadcast().messages());
        if (config.autobroadcast().random()) {
            Collections.shuffle(shuffled, ThreadLocalRandom.current());
        }
        synchronized (queueLock) {
            queue.clear();
            queue.addAll(shuffled);
        }
    }

    private void broadcastNext() {
        String raw = null;
        synchronized (queueLock) {
            raw = queue.pollFirst();
        }
        if (raw == null) {
            rebuildQueue();
            synchronized (queueLock) {
                raw = queue.pollFirst();
            }
            if (raw == null) return;
        }

        Component message = parseMessage(raw);

        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendMessage(message);
        }

        if (plugin.getChatLogger() != null) {
            plugin.getChatLogger().log("AUTOBROADCAST", "CONSOLE", null, raw);
        }
    }

    /**
     * Разбор строки:
     *  - "@key:xxx"           → Component.translatable("xxx")
     *  - строка без пробелов, похожая на ключ перевода (autobroadcast.rules) → translatable
     *  - строка с &-кодами    → legacy serializer (с hex)
     *  - иначе                → MiniMessage (при ошибке — legacy fallback)
     */
    private Component parseMessage(String raw) {
        if (raw == null || raw.isEmpty()) return Component.empty();

        // 1. Явный префикс ключа перевода
        if (raw.startsWith(KEY_PREFIX)) {
            String key = raw.substring(KEY_PREFIX.length()).trim();
            return Component.translatable(key);
        }

        // 2. Старые конфиги: голая строка-ключ перевода
        if (looksLikeTranslationKey(raw)) {
            return Component.translatable(raw);
        }

        // 3. Явные legacy &-коды (MiniMessage их не понимает)
        if (LEGACY_CODE.matcher(raw).find()) {
            return legacySerializer.deserialize(raw);
        }

        // 4. MiniMessage
        try {
            return miniMessage.deserialize(raw);
        } catch (Exception ex) {
            return legacySerializer.deserialize(raw);
        }
    }

    private boolean looksLikeTranslationKey(String raw) {
        return TRANSLATION_KEY.matcher(raw).matches();
    }
}
