package ru.terracraft.chat.manager;

import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.storage.StorageManager;
import ru.terracraft.chat.util.Tasks;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Соц-шпион: состояние включения хранится в БД и подгружается асинхронно
 * при входе игрока. Главный поток не блокируется на запросах к БД.
 */
public class SocialSpyManager {

    private final TerraCraftChatPlugin plugin;
    private final StorageManager storage;
    private final Set<UUID> enabled = ConcurrentHashMap.newKeySet();

    public SocialSpyManager(TerraCraftChatPlugin plugin, StorageManager storage) {
        this.plugin = plugin;
        this.storage = storage;
    }

    /** Асинхронно подгружает состояние соц-шпиона при входе игрока. */
    public void load(Player player) {
        if (!plugin.getChatConfig().modules().socialSpy()) return;
        if (!storage.isAvailable()) return;

        UUID uuid = player.getUniqueId();
        Tasks.supply(plugin, "socialspy/" + player.getName(), () -> storage.isSocialSpy(uuid))
                .thenAccept(value -> {
                    if (Boolean.TRUE.equals(value) && player.isOnline()) {
                        enabled.add(uuid);
                    }
                });
    }

    public boolean toggle(Player player) {
        if (!plugin.getChatConfig().modules().socialSpy()) return false;
        UUID uuid = player.getUniqueId();
        if (enabled.remove(uuid)) {
            storage.setSocialSpy(uuid, false);
            return false;
        } else {
            enabled.add(uuid);
            storage.setSocialSpy(uuid, true);
            return true;
        }
    }

    public boolean isEnabled(Player player) {
        return isEnabled(player.getUniqueId());
    }

    public boolean isEnabled(UUID uuid) {
        return plugin.getChatConfig().modules().socialSpy() && enabled.contains(uuid);
    }

    /** Принудительно выключает соц-шпион (сохраняет выключенное состояние в БД). */
    public void disable(Player player) {
        enabled.remove(player.getUniqueId());
        storage.setSocialSpy(player.getUniqueId(), false);
    }

    /**
     * Убирает игрока из памяти при выходе, НЕ меняя состояние в БД —
     * после перезахода соц-шпион восстановится.
     */
    public void unload(Player player) {
        enabled.remove(player.getUniqueId());
    }

    /** Snapshot — безопасно итерировать, даже если кто-то toggle'ит параллельно. */
    public Set<UUID> getAll() {
        return Set.copyOf(enabled);
    }
}
