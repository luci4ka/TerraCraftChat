package ru.terracraft.chat.format;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;
import ru.terracraft.chat.TerraCraftChatPlugin;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Сообщения над головой игрока (TextDisplay только для владельца).
 *
 * <p>Один общий таймер на плагин (каждые 2 тика) двигает все активные дисплеи
 * и удаляет истёкшие — вместо двух задач на каждого игрока.
 */
public class HeadDisplayManager {

    private final TerraCraftChatPlugin plugin;
    private final Map<UUID, ActiveDisplay> activeDisplays = new ConcurrentHashMap<>();

    private volatile long durationMillis;
    private ScheduledTask ticker;

    private record ActiveDisplay(TextDisplay display, long expiresAt) {}

    public HeadDisplayManager(TerraCraftChatPlugin plugin, int durationSeconds) {
        this.plugin = plugin;
        this.durationMillis = Math.max(1, durationSeconds) * 1000L;
    }

    public void showMessage(Player player, Component message) {
        if (!plugin.getChatConfig().modules().display()) return;
        UUID playerId = player.getUniqueId();
        removeExisting(playerId);
        ensureTicker();

        Location location = player.getLocation().add(0, 2.4, 0);

        TextDisplay display;
        try {
            display = player.getWorld().spawn(location, TextDisplay.class, entity -> {
                entity.text(message);
                entity.setBillboard(Display.Billboard.CENTER);
                entity.setPersistent(false);
                // По умолчанию дисплей невидим никому: показываем только владельцу.
                entity.setVisibleByDefault(false);
                entity.setSeeThrough(false);
                entity.setShadowed(true);
                entity.setDefaultBackground(false);
                entity.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                entity.setAlignment(TextDisplay.TextAlignment.CENTER);
                entity.setTeleportDuration(2);  // интерполяция 2 тика

                Transformation transformation = new Transformation(
                        new Vector3f(0f, 0f, 0f),
                        new AxisAngle4f(0f, 0f, 0f, 1f),
                        new Vector3f(1f, 1f, 1f),
                        new AxisAngle4f(0f, 0f, 0f, 1f)
                );
                entity.setTransformation(transformation);
            });
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Не удалось создать TextDisplay над головой", ex);
            return;
        }

        player.showEntity(plugin, display);
        activeDisplays.put(playerId, new ActiveDisplay(
                display, System.currentTimeMillis() + durationMillis));
    }

    public void updateMessage(Player player, Component message) {
        UUID playerId = player.getUniqueId();
        ActiveDisplay existing = activeDisplays.get(playerId);

        if (existing != null && existing.display().isValid()) {
            existing.display().text(message);
            activeDisplays.put(playerId, new ActiveDisplay(
                    existing.display(), System.currentTimeMillis() + durationMillis));
        } else {
            showMessage(player, message);
        }
    }

    /**
     * Дисплеи создаются с {@code setVisibleByDefault(false)} и показываются
     * только владельцу, поэтому скрывать их от входящего игрока не нужно.
     */
    public void hideAllFrom(Player viewer) {
        // no-op: см. showMessage()
    }

    private void ensureTicker() {
        if (ticker != null && !ticker.isCancelled()) return;
        ticker = plugin.getServer().getGlobalRegionScheduler().runAtFixedRate(
                plugin, task -> tick(), 2L, 2L);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, ActiveDisplay>> it = activeDisplays.entrySet().iterator();

        while (it.hasNext()) {
            Map.Entry<UUID, ActiveDisplay> entry = it.next();
            UUID playerId = entry.getKey();
            ActiveDisplay active = entry.getValue();
            TextDisplay display = active.display();

            Player player = plugin.getServer().getPlayer(playerId);
            if (display == null || !display.isValid()
                    || player == null || !player.isOnline()
                    || now >= active.expiresAt()) {
                it.remove();
                removeDisplay(display);
                continue;
            }

            Location target = player.getLocation().add(0, 2.4, 0);
            if (display.getWorld().equals(target.getWorld())) {
                display.teleport(target);
            }
        }
    }

    private void removeDisplay(TextDisplay display) {
        if (display != null && display.isValid()) {
            display.remove();
        }
    }

    private void removeExisting(UUID playerId) {
        ActiveDisplay existing = activeDisplays.remove(playerId);
        if (existing != null) {
            removeDisplay(existing.display());
        }
    }

    public void shutdown() {
        ScheduledTask current = ticker;
        if (current != null) {
            current.cancel();
            ticker = null;
        }
        for (ActiveDisplay active : activeDisplays.values()) {
            removeDisplay(active.display());
        }
        activeDisplays.clear();
    }

    public void remove(Player player) {
        removeExisting(player.getUniqueId());
    }

    public void reload(int durationSeconds) {
        this.durationMillis = Math.max(1, durationSeconds) * 1000L;
    }
}
