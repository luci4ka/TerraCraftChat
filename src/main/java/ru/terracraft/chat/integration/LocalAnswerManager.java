package ru.terracraft.chat.integration;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.config.ChatConfig;
import ru.terracraft.chat.model.Channel;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальные ответы бота — без внешнего API, по регуляркам из конфига.
 *
 * <p>Возможности:
 * <ul>
 *   <li>альтернативы в регулярке: {@code (где|как).*(спавн|респавн)};</li>
 *   <li>кулдауны: глобальный, на игрока и на тему (ответ);</li>
 *   <li>{@code %player%}, плейсхолдеры PlaceholderAPI, {@code &}-коды и MiniMessage в ответе;</li>
 *   <li>задержка ответа (эффект «печатает»);</li>
 *   <li>в локальном канале ответ виден только тем, кто слышал вопрос (радиус канала).</li>
 * </ul>
 */
public final class LocalAnswerManager {

    private static final Pattern AMP_CODE = Pattern.compile("[&§]([0-9a-fk-orA-FK-OR])");

    private static final Map<Character, String> LEGACY_TO_MM = Map.ofEntries(
            Map.entry('0', "<black>"), Map.entry('1', "<dark_blue>"),
            Map.entry('2', "<dark_green>"), Map.entry('3', "<dark_aqua>"),
            Map.entry('4', "<dark_red>"), Map.entry('5', "<dark_purple>"),
            Map.entry('6', "<gold>"), Map.entry('7', "<gray>"),
            Map.entry('8', "<dark_gray>"), Map.entry('9', "<blue>"),
            Map.entry('a', "<green>"), Map.entry('b', "<aqua>"),
            Map.entry('c', "<red>"), Map.entry('d', "<light_purple>"),
            Map.entry('e', "<yellow>"), Map.entry('f', "<white>"),
            Map.entry('k', "<obfuscated>"), Map.entry('l', "<bold>"),
            Map.entry('m', "<strikethrough>"), Map.entry('n', "<underlined>"),
            Map.entry('o', "<italic>"), Map.entry('r', "<reset>")
    );

    private final TerraCraftChatPlugin plugin;
    private volatile ChatConfig config;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private record CompiledAnswer(Pattern pattern, String topic, String template) {}

    // Иммутабельный снимок с детерминированным порядком (reload подменяет целиком)
    private volatile List<CompiledAnswer> compiledAnswers = List.of();

    // Кулдауны
    private final AtomicLong lastAnswerAt = new AtomicLong(0);
    private final Map<UUID, Long> lastByPlayer = new ConcurrentHashMap<>();
    private final Map<String, Long> lastByTopic = new ConcurrentHashMap<>();

    public LocalAnswerManager(TerraCraftChatPlugin plugin, ChatConfig config) {
        this.plugin = plugin;
        this.config = config;
        compile();
    }

    public void reload(ChatConfig newConfig) {
        this.config = newConfig;
        compile();
    }

    public void compile() {
        if (!config.modules().localAnswers() || !config.localAnswers().enabled()) {
            this.compiledAnswers = List.of();
            return;
        }

        Map<String, CompiledAnswer> byTopic = new LinkedHashMap<>();
        for (var entry : config.localAnswers().answers().entrySet()) {
            try {
                Pattern pattern = Pattern.compile(
                        entry.getKey(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                byTopic.put(entry.getKey(), new CompiledAnswer(pattern, entry.getKey(), entry.getValue()));
            } catch (Exception ex) {
                plugin.getLogger().warning("Некорректная регулярка в localAnswers: " + entry.getKey());
            }
        }
        this.compiledAnswers = List.copyOf(byTopic.values());
    }

    /** Сбрасывает кулдаун игрока при выходе (чтобы не копить UUID в памяти). */
    public void unload(Player player) {
        if (player != null) lastByPlayer.remove(player.getUniqueId());
    }

    /**
     * Проверяет сообщение и, если оно подходит под правило, отвечает.
     *
     * @param sender   автор сообщения (для %player% и PAPI)
     * @param message  текст сообщения (уже после модерации)
     * @param channel  канал, в котором отправлено сообщение
     * @param viewers  зрители, которые видели сообщение (для radiusOnly)
     * @return {@code true}, если бот ответил (или запланировал ответ)
     */
    public boolean checkAndRespond(Player sender, String message,
                                   Channel channel, Collection<? extends Player> viewers) {
        if (!config.modules().localAnswers()) return false;
        List<CompiledAnswer> answers = compiledAnswers;
        if (answers.isEmpty()) return false;

        long now = System.currentTimeMillis();
        UUID playerId = sender.getUniqueId();

        // Глобальный кулдаун
        int globalCooldown = config.localAnswers().cooldownSeconds();
        if (globalCooldown > 0 && (now - lastAnswerAt.get()) < globalCooldown * 1000L) {
            return false;
        }

        // Кулдаун на игрока
        int playerCooldown = config.localAnswers().playerCooldownSeconds();
        Long lastPlayer = lastByPlayer.get(playerId);
        if (playerCooldown > 0 && lastPlayer != null && (now - lastPlayer) < playerCooldown * 1000L) {
            return false;
        }

        String lower = message.toLowerCase(Locale.ROOT);

        for (CompiledAnswer answer : answers) {
            if (!answer.pattern().matcher(lower).find()) continue;

            // Кулдаун на тему (тот же ответ)
            int topicCooldown = config.localAnswers().topicCooldownSeconds();
            Long lastTopic = lastByTopic.get(answer.topic());
            if (topicCooldown > 0 && lastTopic != null && (now - lastTopic) < topicCooldown * 1000L) {
                return false;
            }

            // Резервируем кулдауны сразу, ещё до задержки ответа
            lastAnswerAt.set(now);
            lastByPlayer.put(playerId, now);
            lastByTopic.put(answer.topic(), now);

            deliver(sender, channel, viewers, answer, message);
            return true;
        }

        return false;
    }

    private void deliver(Player sender, Channel channel,
                         Collection<? extends Player> viewers,
                         CompiledAnswer answer, String question) {
        Component response = formatAnswer(sender, answer.template());

        boolean localOnly = config.localAnswers().radiusOnly()
                && channel != null && !channel.isGlobal();

        Runnable deliver = () -> {
            if (localOnly && viewers != null) {
                for (Player viewer : viewers) {
                    if (viewer != null && viewer.isOnline()) {
                        viewer.sendMessage(response);
                    }
                }
            } else {
                Bukkit.broadcast(response);
            }

            if (plugin.getChatLogger() != null) {
                plugin.getChatLogger().log("BOT", sender.getName(), null,
                        "[" + answer.topic() + "] " + question + " => " + answer.template());
            }
        };

        int delayTicks = Math.max(0, config.localAnswers().responseDelayTicks());
        if (delayTicks > 0) {
            try {
                plugin.getServer().getGlobalRegionScheduler().runDelayed(
                        plugin, task -> deliver.run(), delayTicks);
                return;
            } catch (RuntimeException ex) {
                // не удалось запланировать (плагин выключается) — отвечаем сразу
            }
        }
        deliver.run();
    }

    /**
     * Собирает готовый компонент ответа: префикс + шаблон,
     * подставляет %player%, PAPI-плейсхолдеры и конвертирует &/§-коды.
     */
    private Component formatAnswer(Player sender, String template) {
        String raw = config.localAnswers().prefix() + template;

        if (sender != null) {
            raw = raw.replace("%player%", sender.getName());
            if (isPapiEnabled()) {
                raw = PlaceholderAPI.setPlaceholders(sender, raw);
            }
        }

        raw = convertLegacyCodes(raw);

        try {
            return miniMessage.deserialize(raw);
        } catch (Exception ex) {
            return Component.text(raw);
        }
    }

    /**
     * Конвертирует legacy-коды {@code &6} / {@code §6} в теги MiniMessage.
     * Пакетно-видимая — для юнит-тестов.
     */
    static String convertLegacyCodes(String s) {
        if (s == null || s.isEmpty()) return s;
        Matcher m = AMP_CODE.matcher(s);
        StringBuilder out = new StringBuilder(s.length() + 16);
        while (m.find()) {
            String tag = LEGACY_TO_MM.get(Character.toLowerCase(m.group(1).charAt(0)));
            m.appendReplacement(out, Matcher.quoteReplacement(tag != null ? tag : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    private boolean isPapiEnabled() {
        return Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null;
    }
}
