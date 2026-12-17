package ru.terracraft.chat.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.storage.StorageManager;
import ru.terracraft.chat.util.Tasks;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Последний собеседник для {@code /reply}.
 *
 * <p>Значение хранится в БД между сессиями и подгружается асинхронно при
 * входе игрока. Главный поток никогда не ждёт БД: пока данные не пришли,
 * {@link #getLastReply(Player)} возвращает {@code null} (и повторно
 * запускает загрузку).
 */
public class ReplyManager {

    private final TerraCraftChatPlugin plugin;
    private final StorageManager storage;

    private final Map<UUID, UUID> cache = new ConcurrentHashMap<>();
    private final Set<UUID> loaded = ConcurrentHashMap.newKeySet();

    public ReplyManager(TerraCraftChatPlugin plugin, StorageManager storage) {
        this.plugin = plugin;
        this.storage = storage;
    }

    /** Асинхронная предзагрузка при входе. */
    public void load(Player viewer) {
        UUID viewerId = viewer.getUniqueId();
        if (loaded.contains(viewerId)) return;
        if (!storage.isAvailable()) {
            loaded.add(viewerId);
            return;
        }

        Tasks.supply(plugin, "reply/" + viewer.getName(), () -> storage.getReply(viewerId))
                .thenAccept(target -> {
                    if (target != null) cache.putIfAbsent(viewerId, target);
                    loaded.add(viewerId);
                });
    }

    public void setLastReply(Player viewer, Player target) {
        UUID viewerId = viewer.getUniqueId();
        cache.put(viewerId, target.getUniqueId());
        loaded.add(viewerId);
        storage.setReply(viewerId, target.getUniqueId());
    }

    public Player getLastReply(Player viewer) {
        UUID viewerId = viewer.getUniqueId();
        UUID targetId = cache.get(viewerId);

        if (targetId == null && !loaded.contains(viewerId)) {
            // Данные ещё не пришли из БД — запускаем/повторяем загрузку,
            // но main-поток не блокируем.
            load(viewer);
            return null;
        }

        return targetId != null ? Bukkit.getPlayer(targetId) : null;
    }

    /**
     * Сбрасывает кэш при выходе игрока.
     * Значение в БД сохраняется — /reply переживает перезаход.
     */
    public void unload(Player viewer) {
        UUID viewerId = viewer.getUniqueId();
        cache.remove(viewerId);
        loaded.remove(viewerId);
    }
}
