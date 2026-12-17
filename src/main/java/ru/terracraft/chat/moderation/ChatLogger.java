package ru.terracraft.chat.moderation;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.util.Tasks;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * Асинхронный лог чата.
 *
 * <p>Запись из чата только кладёт строку в очередь (не блокирует main-поток),
 * фактический сброс на диск идёт на виртуальном потоке {@link Tasks} или по
 * таймеру AsyncScheduler. При переполнении очереди самые старые строки
 * отбрасываются, чтобы не съесть память при проблемах с диском.
 */
public class ChatLogger {

    /** Максимум строк в очереди (при превышении старые отбрасываются). */
    private static final int MAX_QUEUE_SIZE = 5000;

    /** Порог, после которого сразу запускается внеочередной flush. */
    private static final int FLUSH_THRESHOLD = 100;

    private final TerraCraftChatPlugin plugin;
    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>();
    private final Object ioLock = new Object();

    private volatile BufferedWriter writer;
    private volatile LocalDate currentDate;
    private volatile ScheduledTask flushTask;

    public ChatLogger(TerraCraftChatPlugin plugin) {
        this.plugin = plugin;
    }

    public void open() {
        try {
            File logsFolder = new File(plugin.getDataFolder(), "logs");
            if (!logsFolder.exists() && !logsFolder.mkdirs()) {
                plugin.getLogger().warning("Не удалось создать папку logs!");
                return;
            }

            synchronized (ioLock) {
                this.currentDate = LocalDate.now();
                File logFile = new File(logsFolder, "chat-" + currentDate.format(dateFormatter) + ".log");
                this.writer = new BufferedWriter(new FileWriter(logFile, true));
            }

            // Paper AsyncScheduler: задачу можно отменить в close(),
            // иначе она продолжает тикать после выключения плагина.
            this.flushTask = plugin.getServer().getAsyncScheduler()
                    .runAtFixedRate(plugin, task -> flush(), 5, 5, TimeUnit.SECONDS);

        } catch (IOException e) {
            plugin.getLogger().warning("Не удалось открыть лог чата: " + e.getMessage());
        }
    }

    /**
     * Запись в очередь (не блокирует, безопасно вызывать из main-потока).
     */
    public void log(String type, String sender, String receiver, String message) {
        if (writer == null) return;

        // Пропускаем личные, если отключено
        if (receiver != null && !plugin.getChatConfig().logging().logPrivate()) {
            return;
        }

        // Санитизация: \n и \r в тексте позволяют подделать строки лога
        String safeMessage = message
                .replace("\r", "\\r")
                .replace("\n", "\\n");

        String timestamp = LocalDateTime.now().format(formatter);
        String line;
        if (receiver != null) {
            line = "[" + timestamp + "] [" + type + "] " + sender + " -> " + receiver + ": " + safeMessage;
        } else {
            line = "[" + timestamp + "] [" + type + "] " + sender + ": " + safeMessage;
        }

        queue.add(line);

        // Ограничиваем размер очереди
        while (queue.size() > MAX_QUEUE_SIZE) {
            queue.poll();
        }

        // Быстрый flush — но только на виртуальном потоке, не на main
        if (queue.size() > FLUSH_THRESHOLD) {
            Tasks.runAsync(plugin, "chat-log-flush", this::flush);
        }
    }

    private void flush() {
        synchronized (ioLock) {
            flushLocked();
        }
    }

    private void flushLocked() {
        BufferedWriter w = this.writer;
        if (w == null || queue.isEmpty()) return;

        try {
            LocalDate today = LocalDate.now();
            if (!today.equals(currentDate)) {
                w = rotate(today);
            }

            String line;
            while ((line = queue.poll()) != null) {
                w.write(line);
                w.newLine();
            }
            w.flush();

        } catch (IOException e) {
            plugin.getLogger().warning("Ошибка записи в лог: " + e.getMessage());
        }
    }

    private BufferedWriter rotate(LocalDate newDate) throws IOException {
        BufferedWriter old = this.writer;
        if (old != null) {
            try { old.close(); } catch (IOException ignored) {}
        }
        this.currentDate = newDate;
        File logFile = new File(
                new File(plugin.getDataFolder(), "logs"),
                "chat-" + newDate.format(dateFormatter) + ".log"
        );
        BufferedWriter fresh = new BufferedWriter(new FileWriter(logFile, true));
        this.writer = fresh;
        plugin.getLogger().info("Chat log rotated to " + logFile.getName());
        return fresh;
    }

    public void close() {
        ScheduledTask task = this.flushTask;
        if (task != null) {
            task.cancel();
            this.flushTask = null;
        }

        synchronized (ioLock) {
            // Последний слив очереди (ждём завершения текущего flush, если он идёт)
            flushLocked();

            BufferedWriter w = this.writer;
            this.writer = null;
            if (w == null) return;
            try {
                w.close();
            } catch (IOException e) {
                plugin.getLogger().warning("Ошибка закрытия лога: " + e.getMessage());
            }
        }
    }
}
