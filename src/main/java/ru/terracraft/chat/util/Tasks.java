package ru.terracraft.chat.util;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Мост между main-потоком сервера и блокирующим I/O (JDBC, HTTP, SkinsRestorer).
 *
 * <p>Java 25: все блокирующие задачи выполняются на <b>виртуальных потоках</b>
 * ({@link Executors#newThreadPerTaskExecutor}), поэтому ждать JDBC дешево —
 * поток-носитель не блокируется.
 *
 * <p>Одновременность ограничена семафором: пул соединений MineSQL не бесконечен,
 * и «лавина» из 200 параллельных запросов при массовом входе игроков
 * была бы хуже, чем аккуратная очередь.
 *
 * <p>Пул пересоздаётся автоматически: {@link #shutdown()} вызывается в
 * {@code onDisable}, но при повторном включении плагина (reload менеджером
 * плагинов) {@link #supply} снова создаст рабочий executor, а не будет молча
 * возвращать {@code null}.
 */
public final class Tasks {

    /** Максимум одновременных блокирующих операций. */
    private static final int MAX_CONCURRENT_IO = 32;

    private static final Object LOCK = new Object();

    private static Semaphore permits = new Semaphore(MAX_CONCURRENT_IO);
    private static ExecutorService io = newExecutor();

    private Tasks() {}

    private static ExecutorService newExecutor() {
        return Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("TerraCraftChat-IO-", 0).factory());
    }

    /**
     * Гарантирует, что пул готов к работе (вызывается в {@code onEnable}).
     */
    public static void init() {
        synchronized (LOCK) {
            if (io == null || io.isShutdown()) {
                permits = new Semaphore(MAX_CONCURRENT_IO);
                io = newExecutor();
            }
        }
    }

    private static ExecutorService executor() {
        synchronized (LOCK) {
            if (io == null || io.isShutdown()) {
                permits = new Semaphore(MAX_CONCURRENT_IO);
                io = newExecutor();
            }
            return io;
        }
    }

    /**
     * Выполняет блокирующую операцию на виртуальном потоке.
     * Исключения логируются со stacktrace и дают {@code null}-результат.
     */
    public static <T> CompletableFuture<T> supply(Plugin plugin, String what, Supplier<T> blocking) {
        final Semaphore currentPermits;
        final ExecutorService executor;
        synchronized (LOCK) {
            executor = executor();
            currentPermits = permits;
        }

        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    currentPermits.acquire();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    plugin.getLogger().fine("Async task '" + what + "' cancelled");
                    return null;
                }
                try {
                    return blocking.get();
                } catch (Throwable t) {
                    plugin.getLogger().log(Level.WARNING, "Async task '" + what + "' failed", t);
                    return null;
                } finally {
                    currentPermits.release();
                }
            }, executor);
        } catch (RejectedExecutionException ex) {
            // Пул уже закрыт (выключение плагина) — тихо пропускаем
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Выполняет задачу на виртуальном потоке (результат не нужен). */
    public static void runAsync(Plugin plugin, String what, Runnable task) {
        supply(plugin, what, () -> {
            task.run();
            return null;
        });
    }

    /**
     * Возвращает выполнение в главный поток сервера.
     * Если мы уже в main — выполняет сразу (без лишнего тика задержки).
     */
    public static void sync(Plugin plugin, Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        if (!plugin.isEnabled()) return;
        try {
            plugin.getServer().getGlobalRegionScheduler().execute(plugin, task);
        } catch (RuntimeException ex) {
            // Плагин выключился между проверкой и планированием
            plugin.getLogger().fine("Sync task skipped: " + ex.getMessage());
        }
    }

    /**
     * Гасит пул виртуальных потоков (вызывается в onDisable).
     * Даёт задачам до 2 секунд, чтобы дописать данные.
     * При следующем включении плагина пул будет создан заново.
     */
    public static void shutdown() {
        final ExecutorService executor;
        synchronized (LOCK) {
            executor = io;
            io = null;
            permits = new Semaphore(MAX_CONCURRENT_IO);
        }
        if (executor == null) return;

        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
