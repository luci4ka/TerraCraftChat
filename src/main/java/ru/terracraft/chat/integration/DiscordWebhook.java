package ru.terracraft.chat.integration;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import ru.terracraft.chat.TerraCraftChatPlugin;
import ru.terracraft.chat.config.ChatConfig;
import ru.terracraft.chat.util.Tasks;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Отправка публичного чата в Discord через webhook.
 *
 * <p>Все отправки идут через один выделенный виртуальный поток: это
 * гарантирует порядок сообщений, исключает параллельные flush из таймера и
 * retry, а блокирующий {@link HttpClient#send} на виртуальном потоке дёшев.
 */
public class DiscordWebhook {

    private final TerraCraftChatPlugin plugin;
    private volatile ChatConfig config;
    private volatile HttpClient httpClient;
    private final Gson gson = new Gson();
    private final Deque<String> buffer = new ArrayDeque<>();
    private final Object bufferLock = new Object();

    private ScheduledTask task;
    private ExecutorService sender;
    private volatile boolean running;
    private volatile long retryAfterAt;

    public DiscordWebhook(TerraCraftChatPlugin plugin, ChatConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public synchronized void start() {
        ChatConfig cfg = this.config;
        if (!cfg.modules().discord()) return;
        if (!cfg.discord().enabled() || cfg.discord().webhookUrl().isEmpty()) return;
        if (running) return;

        running = true;
        retryAfterAt = 0L;
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        sender = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("TerraCraftChat-Discord").factory());

        int interval = Math.max(1, cfg.discord().intervalSeconds());
        task = plugin.getServer().getAsyncScheduler().runAtFixedRate(
                plugin, scheduled -> flushAsync(), interval, interval, TimeUnit.SECONDS);

        plugin.getLogger().info("Discord webhook запущен (интервал "
                + cfg.discord().intervalSeconds() + " сек).");
    }

    public synchronized void stop() {
        ScheduledTask currentTask = this.task;
        if (currentTask != null) {
            currentTask.cancel();
            this.task = null;
        }
        running = false;

        ExecutorService currentSender = this.sender;
        this.sender = null;
        if (currentSender != null) {
            // Финальный flush — дожидаемся завершения очереди
            try {
                currentSender.execute(this::flush);
            } catch (RejectedExecutionException ignored) {
                // уже закрыт
            }
            currentSender.shutdown();
            try {
                if (!currentSender.awaitTermination(3, TimeUnit.SECONDS)) {
                    currentSender.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                currentSender.shutdownNow();
            }
        }

        HttpClient currentClient = this.httpClient;
        this.httpClient = null;
        if (currentClient != null) {
            currentClient.close();
        }
    }

    public void queue(String player, String world, String message) {
        ChatConfig cfg = this.config;
        if (!cfg.modules().discord()) return;
        if (!cfg.discord().enabled() || cfg.discord().webhookUrl().isEmpty()) return;

        String formatted = cfg.discord().format()
                .replace("%player%", player)
                .replace("%world%", world)
                .replace("%message%", message);

        synchronized (bufferLock) {
            if (buffer.size() >= cfg.discord().maxBuffer()) buffer.pollFirst();
            buffer.addLast(formatted);
        }
    }

    private void flushAsync() {
        ExecutorService current = this.sender;
        if (!running || current == null) return;
        try {
            current.execute(this::flush);
        } catch (RejectedExecutionException ignored) {
            // плагин выключается
        }
    }

    private void flush() {
        if (System.currentTimeMillis() < retryAfterAt) return;

        String payload;
        synchronized (bufferLock) {
            if (buffer.isEmpty()) return;

            StringBuilder sb = new StringBuilder();
            while (!buffer.isEmpty()) {
                String next = buffer.pollFirst();
                if (sb.length() + next.length() + 2 > 1900) {
                    buffer.addFirst(next);
                    break;
                }
                if (sb.length() > 0) sb.append("\n");
                sb.append(next);
            }
            payload = sb.toString();
        }
        if (payload.isEmpty()) return;
        send(payload);
    }

    private void send(String content) {
        HttpClient client = this.httpClient;
        if (client == null) return;
        ChatConfig cfg = this.config;

        try {
            JsonObject body = new JsonObject();
            body.addProperty("username", cfg.discord().username());
            body.addProperty("content", content);

            // === Ключевое: не парсим @everyone/@here/роли ===
            JsonObject allowedMentions = new JsonObject();
            allowedMentions.add("parse", new JsonArray()); // пустой массив
            body.add("allowed_mentions", allowedMentions);

            String json = gson.toJson(body);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(cfg.discord().webhookUrl()))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "TerraCraftChat/1.0")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();

            if (code == 429) {
                long retryAfterMs = parseRetryAfter(response);
                retryAfterAt = System.currentTimeMillis() + retryAfterMs;
                plugin.getLogger().warning("Discord rate limit! Retry after "
                        + retryAfterMs + " ms. Сообщение возвращено в буфер.");

                synchronized (bufferLock) {
                    if (buffer.size() >= cfg.discord().maxBuffer()) {
                        buffer.pollFirst();
                    }
                    buffer.addFirst(content);
                }
                return;
            }

            if (code >= 400) {
                plugin.getLogger().warning("Discord webhook: HTTP " + code
                        + " — " + response.body());
            }

        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Discord webhook send failed", ex);
        }
    }

    /**
     * Парсит Retry-After из заголовков (секунды) или из JSON (retry_after, сек).
     */
    private long parseRetryAfter(HttpResponse<String> response) {
        var header = response.headers().firstValue("Retry-After");
        if (header.isPresent()) {
            try {
                return (long) (Double.parseDouble(header.get()) * 1000);
            } catch (NumberFormatException ignored) {}
        }
        try {
            JsonObject json = gson.fromJson(response.body(), JsonObject.class);
            if (json != null && json.has("retry_after")) {
                return (long) (json.get("retry_after").getAsDouble() * 1000);
            }
        } catch (Exception ignored) {}
        return 1000;
    }

    public void reload(ChatConfig newConfig) {
        this.config = newConfig;
        boolean shouldRun = newConfig.modules().discord()
                && newConfig.discord().enabled()
                && !newConfig.discord().webhookUrl().isEmpty();

        if (shouldRun && !running) {
            start();
        } else if (!shouldRun && running) {
            // Останавливаем вне главного потока: финальный flush не должен лагать main
            Tasks.runAsync(plugin, "discord-stop", this::stop);
        }
        // Если и было, и осталось включённым — новый конфиг подхватится
        // при следующей отправке (config читается на каждом flush/send).
    }
}
