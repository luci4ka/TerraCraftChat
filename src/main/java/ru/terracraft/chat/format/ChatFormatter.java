package ru.terracraft.chat.format;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.config.ChatConfig;
import ru.terracraft.chat.model.ChatMessage;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ChatFormatter {

    private final TerraCraftChatPlugin plugin;
    private volatile ChatConfig config;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private final LegacyComponentSerializer legacySerializer =
            LegacyComponentSerializer.legacyAmpersand().toBuilder()
                    .hexColors()
                    .build();

    // ===== Конвертер &-кодов в MiniMessage =====
    private static final Pattern AMP_CODE = Pattern.compile("&([0-9a-fk-or])");
    private static final Map<Character, String> AMP_TO_MM = Map.ofEntries(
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

    // ===== Маркеры =====
    private static final String MENTION_START = "\u0001";
    private static final String MENTION_END = "\u0002";
    private static final String ITEM_MARKER = "\u0003";
    private static final String INV_MARKER = "\u0004";
    private static final String EMOJI_MARKER_START = "\u0005";
    private static final String EMOJI_MARKER_END = "\u0006";

    // ===== Regex =====
    private static final Pattern MENTION_PATTERN = Pattern.compile("@([A-Za-z0-9_]{3,16})");
    private static final Pattern MENTION_MARKER_PATTERN = Pattern.compile(
            "\u0001([A-Za-z0-9_]{3,16})\u0002"
    );
    private static final Pattern EMOJI_MARKER_PATTERN = Pattern.compile(
            "\u0005([a-z0-9_]+)\u0006"
    );
    private static final Pattern URL_PATTERN = Pattern.compile(
            "(https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)"
    );

    /** Звук упоминания, разобранный один раз (а не на каждое сообщение). */
    private volatile Sound mentionSound;
    private volatile boolean mentionSoundResolved;

    public ChatFormatter(TerraCraftChatPlugin plugin, ChatConfig config) {
        this.plugin = plugin;
        this.config = config;
        resolveMentionSound();
    }

    public void reload(ChatConfig newConfig) {
        this.config = newConfig;
        resolveMentionSound();
    }

    // ============================================================
    //  КОНВЕРТ СООБЩЕНИЯ
    // ============================================================

    /**
     * Всё, что не зависит от зрителя и считается <b>один раз на сообщение</b>:
     * PAPI-плейсхолдеры, &-коды, кликабельная команда ответа и голова отправителя.
     *
     * <p>Раньше PAPI вызывался для каждого зрителя — на сервере с сотней
     * онлайна это сотня разборов одного и того же формата на каждое сообщение.
     */
    public record Envelope(String format, Component head, String msgCommand) {}

    /**
     * Сообщение, разобранное один раз на отправителя (эмодзи, упоминания,
     * [item], ссылки, &-коды). От зрителя зависит только [inv] и кнопки.
     */
    public record PreparedMessage(Component base, boolean hasInv) {}

    public Envelope envelope(Player sender, String formatKey) {
        String format = config.formats().byKey(formatKey);
        format = convertAmpToMiniMessage(applyPapi(sender, format));

        String msgCommand = "/msg " + sender.getName() + " ";
        format = format.replace("{msg_command}", msgCommand);

        return new Envelope(format, plugin.getSkinHeadCache().head(sender), msgCommand);
    }

    // ============================================================
    //  ПУБЛИЧНЫЙ ЧАТ
    // ============================================================

    public Component formatChannel(Player sender, String plainMessage, Player viewer,
                                   Envelope envelope, UUID messageId) {
        return formatChannel(sender, prepareMessage(sender, plainMessage), viewer, envelope, messageId);
    }

    /** Вариант с заранее подготовленным сообщением: общая часть не пересчитывается на зрителя. */
    public Component formatChannel(Player sender, PreparedMessage prepared, Player viewer,
                                   Envelope envelope, UUID messageId) {
        // 1. Резолверы
        TagResolver.Builder resolver = TagResolver.builder();
        resolver.resolver(Placeholder.component("display_name", sender.displayName()));
        resolver.resolver(Placeholder.unparsed("sender_name", sender.getName()));
        resolver.resolver(Placeholder.unparsed("world", sender.getWorld().getName()));
        resolver.resolver(Placeholder.component("sender_head", envelope.head()));

        // 2. Сообщение: от зрителя зависит только [inv]
        Component messageComponent = prepared.base();
        if (prepared.hasInv()) {
            if (sender.getUniqueId().equals(viewer.getUniqueId())) {
                // Отправитель видит свой же текст — ссылка на свой инвентарь ему не нужна
                messageComponent = messageComponent.replaceText(builder -> builder
                        .matchLiteral(INV_MARKER)
                        .replacement("[inv]"));
            } else {
                messageComponent = replaceInvMarker(sender, viewer, messageComponent);
            }
        }
        resolver.resolver(Placeholder.component("message", messageComponent));

        Component result = miniMessage.deserialize(envelope.format(), resolver.build());

        // 3. Кнопка удаления
        if (config.modules().delete() && config.delete().enabled()
                && messageId != null
                && viewer.hasPermission("terracraftchat.moderator")) {
            result = result.append(Component.space()).append(buildDeleteButton(messageId));
        }

        // 4. Панель треда
        if (config.modules().threads() && config.threads().enabled() && messageId != null) {
            Optional<ChatMessage> msgOpt = plugin.getChatMessageRegistry().get(messageId);
            if (msgOpt.isPresent()) {
                result = result.append(buildThreadPanel(msgOpt.get()));
            }
        }

        return result;
    }

    /** Удобный шорткат для случаев, когда зритель один (голова над головой, тесты). */
    public Component formatChannel(Player sender, String plainMessage, Player viewer,
                                   String formatKey, UUID messageId) {
        return formatChannel(sender, plainMessage, viewer, envelope(sender, formatKey), messageId);
    }

    // ============================================================
    //  ТРЕДЫ
    // ============================================================

    public Component buildThreadPanel(ChatMessage msg) {
        Component panel = Component.empty();

        Component replyBtn = Component.text("[↩]")
                .color(NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand("/thread_reply " + msg.getId()))
                .hoverEvent(Component.translatable("chat.thread-button-hover"));
        panel = panel.append(replyBtn);

        if (msg.getThreadSize() > 0) {
            int shown = config.threads().inlineThreadSize();
            List<ChatMessage.ThreadReply> recent = msg.getRecentReplies(shown);

            for (ChatMessage.ThreadReply reply : recent) {
                Component line = Component.text("\n  ↳ ", NamedTextColor.DARK_GRAY)
                        .append(Component.text(reply.authorName(), NamedTextColor.GRAY))
                        .append(Component.text(": ", NamedTextColor.DARK_GRAY))
                        .append(Component.text(reply.text(), NamedTextColor.WHITE));
                panel = panel.append(line);
            }

            int hidden = msg.getThreadSize() - recent.size();
            if (hidden > 0) {
                panel = panel.append(Component.text("\n  ")
                        .append(Component.translatable("chat.thread-more",
                                Argument.string("count", String.valueOf(hidden)))));
            }
        }

        return Component.text(" ").append(panel);
    }

    public Component formatThreadReply(ChatMessage parent, ChatMessage.ThreadReply reply) {
        return Component.text()
                .append(Component.text("  ↳ ", NamedTextColor.DARK_GRAY))
                .append(Component.text(reply.authorName(), NamedTextColor.GRAY))
                .append(Component.text(" ", NamedTextColor.DARK_GRAY))
                .append(Component.translatable(
                        "chat.thread-replied",
                        Argument.string("target", parent.getSenderName())
                ))
                .append(Component.text(": ", NamedTextColor.DARK_GRAY))
                .append(Component.text(reply.text(), NamedTextColor.WHITE))
                .build();
    }

    // ============================================================
    //  ЛИЧНЫЕ СООБЩЕНИЯ
    // ============================================================

    public Component formatPrivateToSender(Player sender, Player receiver, Component originalMessage) {
        return formatPrivateWith(sender, receiver, originalMessage,
                config.formats().privateMsg(), true);
    }

    public Component formatPrivateToReceiver(Player sender, Player receiver, Component originalMessage) {
        return formatPrivateWith(sender, receiver, originalMessage,
                config.formats().privateMsg(), false);
    }

    public Component formatReplyToSender(Player sender, Player receiver, Component originalMessage) {
        return formatPrivateWith(sender, receiver, originalMessage,
                config.formats().reply(), true);
    }

    public Component formatReplyToReceiver(Player sender, Player receiver, Component originalMessage) {
        return formatPrivateWith(sender, receiver, originalMessage,
                config.formats().reply(), false);
    }

    private Component formatPrivateWith(Player sender, Player receiver,
                                        Component originalMessage, String formatString,
                                        boolean isSenderCopy) {
        formatString = convertAmpToMiniMessage(applyPapi(sender, formatString));

        String plain = PlainTextComponentSerializer.plainText().serialize(originalMessage);

        Player viewerForParse = isSenderCopy ? sender : receiver;
        PreparedMessage prepared = prepareMessage(sender, plain);
        Component messageComponent = prepared.base();
        if (prepared.hasInv()) {
            messageComponent = sender.getUniqueId().equals(viewerForParse.getUniqueId())
                    ? messageComponent.replaceText(builder -> builder
                            .matchLiteral(INV_MARKER).replacement("[inv]"))
                    : replaceInvMarker(sender, viewerForParse, messageComponent);
        }

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("sender", sender.displayName()))
                .resolver(Placeholder.component("receiver", receiver.displayName()))
                .resolver(Placeholder.component("sender_head", plugin.getSkinHeadCache().head(sender)))
                .resolver(Placeholder.component("receiver_head", plugin.getSkinHeadCache().head(receiver)))
                .resolver(Placeholder.component("message", messageComponent))
                .build();

        return miniMessage.deserialize(formatString, resolver);
    }

    // ============================================================
    //  ПАРСИНГ СООБЩЕНИЯ
    // ============================================================

    /**
     * Разбирает текст сообщения один раз на отправителя: эмодзи, упоминания,
     * [item], [inv]-маркер, &-коды, кликабельные ссылки.
     */
    public PreparedMessage prepareMessage(Player sender, String plainMessage) {
        String working = plainMessage;

        if (config.modules().emoji()
                && config.emoji().enabled()
                && sender.hasPermission("terracraftchat.emoji")) {
            working = plugin.getEmojiManager().replaceWithMarkers(working);
        }

        String marked = config.modules().mentions()
                ? MENTION_PATTERN.matcher(working)
                        .replaceAll(MENTION_START + "$1" + MENTION_END)
                : working;

        if (config.modules().display()) {
            if (config.display().itemPlaceholderEnabled() && sender.hasPermission("terracraftchat.item")) {
                marked = replaceWithLimit(marked, "[item]", ITEM_MARKER,
                        config.display().maxItemPlaceholders());
            }

            if (config.display().invPlaceholderEnabled()
                    && sender.hasPermission("terracraftchat.inv")) {
                marked = replaceWithLimit(marked, "[inv]", INV_MARKER,
                        config.display().maxInvPlaceholders());
            }
        }

        // Для сообщения игрока используем legacySerializer (он понимает &)
        Component parsed = sender.hasPermission("terracraftchat.color")
                ? legacySerializer.deserialize(marked)
                : Component.text(marked);

        Component result = parsed;

        if (marked.contains(MENTION_START)) {
            result = replaceMentionMarkers(result);
        }
        if (marked.contains(ITEM_MARKER)) {
            result = replaceItemMarker(sender, result);
        }
        if (marked.contains(EMOJI_MARKER_START)) {
            result = replaceEmojiMarkers(result);
        }

        result = makeLinksClickable(result);

        return new PreparedMessage(result, marked.contains(INV_MARKER));
    }

    // ============================================================
    //  ЗАМЕНЫ МАРКЕРОВ
    // ============================================================

    private Component replaceMentionMarkers(Component component) {
        Component step1 = component.replaceText(builder -> builder
                .match(MENTION_MARKER_PATTERN)
                .replacement((match, original) -> buildMention(match.group(1))));

        Component step2 = step1.replaceText(builder -> builder
                .matchLiteral(MENTION_START).replacement(Component.empty()));
        return step2.replaceText(builder -> builder
                .matchLiteral(MENTION_END).replacement(Component.empty()));
    }

    private Component buildMention(String name) {
        String highlight = config.mentions().highlight();
        if (highlight == null || highlight.isBlank()) {
            return Component.text("@" + name).color(NamedTextColor.YELLOW);
        }
        try {
            return miniMessage.deserialize(highlight, Placeholder.unparsed("player", name));
        } catch (Exception ex) {
            return Component.text("@" + name).color(NamedTextColor.YELLOW);
        }
    }

    private Component replaceInvMarker(Player sender, Player viewer, Component component) {
        int ttlSec = config.display().invTokenTtlSeconds();
        String token = plugin.getInvTokenManager().create(
                sender, viewer, ttlSec * 1000L
        );

        Component invComponent = Component.translatable(
                        "chat.inv-label",
                        Argument.string("player", sender.getName())
                )
                .clickEvent(ClickEvent.runCommand("/inv_show " + token))
                .hoverEvent(Component.translatable(
                        "chat.inv-hover",
                        Argument.string("player", sender.getName())
                ));

        return component.replaceText(builder -> builder
                .matchLiteral(INV_MARKER)
                .replacement(invComponent)
        );
    }

    private Component replaceItemMarker(Player sender, Component component) {
        ItemStack item = sender.getInventory().getItemInMainHand();

        Component replacement = item.isEmpty()
                ? Component.translatable("chat.item-hand-empty")
                : Component.translatable(item).hoverEvent(item);

        return component.replaceText(builder -> builder
                .matchLiteral(ITEM_MARKER)
                .replacement(replacement)
        );
    }

    private Component replaceEmojiMarkers(Component component) {
        return component.replaceText(builder -> builder
                .match(EMOJI_MARKER_PATTERN)
                .replacement((match, original) -> {
                    String code = match.group(1);
                    String raw = plugin.getEmojiManager().getRaw(code);
                    if (raw == null) {
                        return Component.text(":" + code + ":");
                    }
                    return miniMessage.deserialize(raw);
                })
        );
    }

    private Component makeLinksClickable(Component component) {
        return component.replaceText(builder -> builder
                .match(URL_PATTERN)
                .replacement((match, original) -> {
                    String url = match.group();
                    return Component.text(url).clickEvent(ClickEvent.openUrl(url));
                })
        );
    }

    private String replaceWithLimit(String input, String find, String marker, int max) {
        if (max <= 0) return input;

        int index = 0;
        int count = 0;
        StringBuilder result = new StringBuilder();

        while (true) {
            int found = input.indexOf(find, index);
            if (found == -1) {
                result.append(input.substring(index));
                break;
            }
            result.append(input, index, found);
            if (count < max) {
                result.append(marker);
                count++;
            } else {
                result.append(find);
            }
            index = found + find.length();
        }
        return result.toString();
    }

    // ============================================================
    //  УПОМИНАНИЯ
    // ============================================================

    public void notifyMentions(Player sender, String plainMessage, Collection<Player> viewers) {
        if (!config.modules().mentions()) return;
        Sound sound = mentionSound;
        if (sound == null) return;

        Set<UUID> viewerIds = new HashSet<>();
        for (Player p : viewers) viewerIds.add(p.getUniqueId());

        Matcher matcher = MENTION_PATTERN.matcher(plainMessage);
        while (matcher.find()) {
            String name = matcher.group(1);
            Player mentioned = Bukkit.getPlayerExact(name);
            if (mentioned == null || mentioned.equals(sender)) continue;
            if (!viewerIds.contains(mentioned.getUniqueId())) continue;
            mentioned.playSound(mentioned.getLocation(), sound, 1.0f, 1.0f);
        }
    }

    private void resolveMentionSound() {
        mentionSoundResolved = true;
        mentionSound = null;

        String soundName = config.mentions().sound();
        if (soundName == null || soundName.isEmpty()) return;

        try {
            NamespacedKey key = NamespacedKey.fromString(soundName);
            if (key == null) return;
            mentionSound = Registry.SOUNDS.get(key);
        } catch (Exception ignored) {
            // некорректный звук в конфиге — упоминания без звука
        }
    }

    // ============================================================
    //  ДОПОЛНИТЕЛЬНЫЕ МЕТОДЫ
    // ============================================================

    private String applyPapi(Player player, String formatString) {
        if (!isPapiEnabled()) {
            return formatString;
        }
        return PlaceholderAPI.setPlaceholders(player, formatString);
    }

    private Component buildDeleteButton(UUID messageId) {
        return miniMessage.deserialize(config.delete().button())
                .clickEvent(ClickEvent.runCommand("/chat_delete " + messageId))
                .hoverEvent(Component.translatable("chat.delete-button-hover"));
    }

    // ============================================================
    //  СОЦ-ШПИОН
    // ============================================================

    public Component formatSocialSpy(String type, Player sender, Player receiver, String message) {
        String format = convertAmpToMiniMessage(applyPapi(sender, config.socialSpy().format()));

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.unparsed("type", type))
                .resolver(Placeholder.component("sender", sender.displayName()))
                .resolver(Placeholder.component("receiver", receiver.displayName()))
                .resolver(Placeholder.unparsed("message", message))
                .build();

        return miniMessage.deserialize(format, resolver);
    }

    public Component formatGroupMessage(Player sender, String groupName,
                                        String message, Player viewer) {
        String format = convertAmpToMiniMessage(
                applyPapi(sender, config.formats().byKey("group")));

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.unparsed("group", groupName))
                .resolver(Placeholder.component("sender", sender.displayName()))
                .resolver(Placeholder.component("sender_head", plugin.getSkinHeadCache().head(sender)))
                .resolver(Placeholder.component("message", prepareMessage(sender, message).base()))
                .build();

        return miniMessage.deserialize(format, resolver);
    }

    // ============================================================
    //  RP-КОМАНДЫ
    // ============================================================

    public Component formatMe(Player sender, String action, Player viewer) {
        return formatRp(applyPapi(sender, config.rp().meFormat()), sender, action, null);
    }

    public Component formatDo(Player sender, String action, Player viewer) {
        return formatRp(applyPapi(sender, config.rp().doFormat()), sender, action, null);
    }

    public Component formatTry(Player sender, String action, boolean success, Player viewer) {
        return formatRp(applyPapi(sender, config.rp().tryFormat()), sender, action,
                success ? config.rp().trySuccess() : config.rp().tryFail());
    }

    public Component formatRoll(Player sender, int result, int max, Player viewer) {
        String format = convertAmpToMiniMessage(applyPapi(sender, config.rp().rollFormat()));

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("player", sender.displayName()))
                .resolver(Placeholder.unparsed("result", String.valueOf(result)))
                .resolver(Placeholder.unparsed("max", String.valueOf(max)))
                .build();
        return miniMessage.deserialize(format, resolver);
    }

    private Component formatRp(String rawFormat, Player sender, String action, String result) {
        TagResolver.Builder builder = TagResolver.builder()
                .resolver(Placeholder.component("player", sender.displayName()))
                .resolver(Placeholder.unparsed("message", action));
        if (result != null) {
            builder.resolver(Placeholder.parsed("result", result));
        }
        return miniMessage.deserialize(convertAmpToMiniMessage(rawFormat), builder.build());
    }

    // ============================================================
    //  BROADCAST
    // ============================================================

    public Component formatBroadcast(String message) {
        Component msgComponent = LegacyComponentSerializer.legacyAmpersand()
                .deserialize(message);

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("message", msgComponent))
                .build();
        return miniMessage.deserialize(config.formats().broadcast(), resolver);
    }

    // ============================================================
    //  ХЕЛПЕРЫ
    // ============================================================

    /** Уведомление о том, что в локальном радиусе больше никого нет. */
    public Component formatNoOneNearby() {
        String raw = config.formats().noOneNearby();
        if (raw == null || raw.isBlank()) return Component.empty();
        try {
            return miniMessage.deserialize(raw);
        } catch (Exception ex) {
            return Component.text(raw);
        }
    }

    private boolean isPapiEnabled() {
        return Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null;
    }

    /**
     * Конвертирует legacy &-коды в MiniMessage-теги.
     * Работает только для formatString (не для текста игрока).
     */
    private static String convertAmpToMiniMessage(String s) {
        if (s == null || s.isEmpty()) return s;
        Matcher m = AMP_CODE.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String tag = AMP_TO_MM.get(m.group(1).charAt(0));
            m.appendReplacement(out, Matcher.quoteReplacement(tag != null ? tag : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }
}
