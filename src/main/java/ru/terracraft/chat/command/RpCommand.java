package ru.terracraft.chat.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.moderation.ChatModerator;
import ru.terracraft.chat.util.MessageUtil;

import java.util.concurrent.ThreadLocalRandom;

/**
 * RP-команды: /me, /do, /try, /roll.
 *
 * <p>Требуют право {@code terracraftchat.rp} и проходят ту же модерацию
 * (anti-crash, реклама, кулдаун, мат, капс), что и обычный чат.
 */
public class RpCommand {

    private static final String PERMISSION = "terracraftchat.rp";

    private final TerraCraftChatPlugin plugin;

    public RpCommand(TerraCraftChatPlugin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        // /me <action>
        LiteralArgumentBuilder<CommandSourceStack> me = Commands.literal("me")
                .then(Commands.argument("action", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            if (!(ctx.getSource().getSender() instanceof Player sender)) return 0;
                            String action = moderate(sender, StringArgumentType.getString(ctx, "action"));
                            if (action == null) return 0;
                            broadcastRp(sender, plugin.getChatFormatter().formatMe(sender, action, sender));
                            return 1;
                        }));

        // /do <action>
        LiteralArgumentBuilder<CommandSourceStack> doCmd = Commands.literal("do")
                .then(Commands.argument("action", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            if (!(ctx.getSource().getSender() instanceof Player sender)) return 0;
                            String action = moderate(sender, StringArgumentType.getString(ctx, "action"));
                            if (action == null) return 0;
                            broadcastRp(sender, plugin.getChatFormatter().formatDo(sender, action, sender));
                            return 1;
                        }));

        // /try <action>
        LiteralArgumentBuilder<CommandSourceStack> tryCmd = Commands.literal("try")
                .then(Commands.argument("action", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            if (!(ctx.getSource().getSender() instanceof Player sender)) return 0;
                            String action = moderate(sender, StringArgumentType.getString(ctx, "action"));
                            if (action == null) return 0;
                            boolean success = ThreadLocalRandom.current().nextBoolean();
                            broadcastRp(sender, plugin.getChatFormatter().formatTry(sender, action, success, sender));
                            return 1;
                        }));

        // /roll [max]
        LiteralArgumentBuilder<CommandSourceStack> roll = Commands.literal("roll")
                .executes(ctx -> {
                    if (!(ctx.getSource().getSender() instanceof Player sender)) return 0;
                    if (!checkPermission(sender)) return 0;
                    int result = ThreadLocalRandom.current().nextInt(6) + 1;
                    broadcastRp(sender, plugin.getChatFormatter().formatRoll(sender, result, 6, sender));
                    return 1;
                })
                .then(Commands.argument("max", IntegerArgumentType.integer(1, 1000))
                        .executes(ctx -> {
                            if (!(ctx.getSource().getSender() instanceof Player sender)) return 0;
                            if (!checkPermission(sender)) return 0;
                            int max = IntegerArgumentType.getInteger(ctx, "max");
                            int result = ThreadLocalRandom.current().nextInt(max) + 1;
                            broadcastRp(sender, plugin.getChatFormatter().formatRoll(sender, result, max, sender));
                            return 1;
                        }));

        // Регистрация через LifecycleEventManager
        plugin.getLifecycleManager().registerEventHandler(
                LifecycleEvents.COMMANDS,
                event -> {
                    event.registrar().register(me.build());
                    event.registrar().register(doCmd.build());
                    event.registrar().register(tryCmd.build());
                    event.registrar().register(roll.build());
                }
        );
    }

    private boolean checkPermission(Player sender) {
        if (!MessageUtil.requireModule(sender, plugin.getChatConfig().modules().rp())) {
            return false;
        }
        if (sender.hasPermission(PERMISSION)) return true;
        MessageUtil.sendPrefixed(sender, "chat.no-permission");
        return false;
    }

    /**
     * Проверяет право и прогоняет текст через модерацию чата.
     *
     * @return отмодерированный текст или {@code null}, если сообщение заблокировано
     */
    private String moderate(Player sender, String action) {
        if (!checkPermission(sender)) return null;

        ChatModerator.Bypass bypass = new ChatModerator.Bypass(
                sender.hasPermission("terracraftchat.bypass.ads"),
                sender.hasPermission("terracraftchat.bypass.swear"),
                sender.hasPermission("terracraftchat.bypass.levenshtein"),
                sender.hasPermission("terracraftchat.bypass.flood"),
                sender.hasPermission("terracraftchat.bypass.crash"),
                sender.hasPermission("terracraftchat.bypass.cooldown"),
                sender.hasPermission("terracraftchat.bypass.duplicate")
        );

        ChatModerator.Outcome outcome = plugin.getChatModerator()
                .checkAndRecord(sender.getUniqueId(), action, bypass, 0);

        return switch (outcome) {
            case ChatModerator.Outcome.Allowed allowed -> allowed.message();
            case ChatModerator.Outcome.Censored censored -> censored.message();
            case ChatModerator.Outcome.Blocked blocked -> {
                MessageUtil.notifyBlocked(plugin, sender, blocked);
                yield null;
            }
        };
    }

    /**
     * Рассылает RP-сообщение в радиусе из конфига.
     * Если radius <= 0 — всем на сервере.
     * Учитывает ignore-лист (viewer игнорирует sender — не видит).
     */
    private void broadcastRp(Player sender, Component message) {
        var ignoreManager = plugin.getIgnoreManager();
        int radius = plugin.getChatConfig().channels().rpRadius();

        if (radius <= 0) {
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (ignoreManager.isIgnoring(viewer, sender)) continue;
                viewer.sendMessage(message);
            }
            return;
        }

        int radiusSq = radius * radius;
        boolean senderIncluded = false;

        for (Player viewer : sender.getWorld().getPlayers()) {
            if (ignoreManager.isIgnoring(viewer, sender)) continue;
            if (viewer.getLocation().distanceSquared(sender.getLocation()) > radiusSq) continue;

            viewer.sendMessage(message);
            if (viewer.equals(sender)) senderIncluded = true;
        }

        // Отправитель всегда видит своё RP-сообщение, даже если вне радиуса
        if (!senderIncluded) {
            sender.sendMessage(message);
        }
    }
}
