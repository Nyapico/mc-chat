package net.domchat.proxy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/** REST polling owns one daemon; its cursor is memory-only and never replays startup history. */
final class DiscordInbound implements AutoCloseable {
    record Reply(int status, String body) {}
    record Line(String name, String message) {}
    interface Transport { Reply get(String path) throws Exception; }
    interface Sleeper { void sleep(long millis) throws InterruptedException; }

    private final Transport transport;
    private final BiConsumer<String, String> receiver;
    private final Logger logger;
    private final String messagesPath;
    private final long pollMillis;
    private final Sleeper sleeper;
    private final LongSupplier clock;
    private final ExecutorService worker;
    private volatile boolean running = true;
    private String selfId;
    private String last;

    DiscordInbound(String token, ProxyConfig config, BiConsumer<String, String> receiver, Logger logger) {
        this(new RestTransport(token), config.discord().channelId(), receiver, logger,
                config.discord().pollSeconds(), Thread::sleep, System::currentTimeMillis, true);
    }

    DiscordInbound(Transport transport, String channelId, BiConsumer<String, String> receiver, Logger logger,
                   int pollSeconds, Sleeper sleeper, LongSupplier clock, boolean start) {
        if (!channelId.matches("[0-9]{17,20}")) throw new IllegalArgumentException("channel");
        this.transport = transport;
        this.receiver = receiver;
        this.logger = logger;
        this.messagesPath = "/channels/" + channelId + "/messages";
        this.pollMillis = Math.max(1, Math.min(30, pollSeconds)) * 1000L;
        this.sleeper = sleeper;
        this.clock = clock;
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "domchat-discord-inbound");
            thread.setDaemon(true);
            return thread;
        });
        if (start) worker.submit(this::loop);
    }

    private void loop() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                try { pollOnce(); }
                catch (InterruptedException e) { throw e; }
                catch (Exception ignored) { /* Retry next cycle; never log messages, secrets or responses. */ }
                if (running) sleeper.sleep(pollMillis);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    void pollOnce() throws Exception {
        if (!running) return;
        if (selfId == null) {
            JsonElement me = get("/users/@me");
            if (me == null) return;
            selfId = id(me.getAsJsonObject());
            if (selfId == null) throw new IOException("identity unavailable");
        }
        if (last == null) {
            JsonElement latest = get(messagesPath + "?limit=1");
            if (latest == null) return;
            JsonArray messages = latest.getAsJsonArray();
            if (messages.isEmpty()) {
                last = Long.toString(Math.max(0, clock.getAsLong() - 1420070400000L) << 22);
            } else {
                last = id(messages.get(0).getAsJsonObject());
                if (last == null) throw new IOException("cursor unavailable");
            }
            return; // The latest message is a cursor only, never an inbound utterance.
        }
        while (running) {
            JsonElement response = get(messagesPath + "?after=" + last + "&limit=50");
            if (response == null) return;
            JsonArray batch = response.getAsJsonArray();
            List<JsonObject> messages = new ArrayList<>();
            for (JsonElement element : batch) {
                if (element.isJsonObject() && id(element.getAsJsonObject()) != null)
                    messages.add(element.getAsJsonObject());
            }
            messages.sort(Comparator.comparing(message -> new BigInteger(id(message))));
            String before = last;
            for (JsonObject message : messages) {
                if (!running) return;
                String next = id(message);
                if (new BigInteger(next).compareTo(new BigInteger(last)) <= 0) continue;
                Line line = line(message, selfId);
                if (line != null) receiver.accept(line.name(), line.message());
                last = next; // Filtered messages must advance the cursor too.
            }
            if (batch.size() != 50 || before.equals(last)) return;
        }
    }

    private JsonElement get(String path) throws Exception {
        while (running && !Thread.currentThread().isInterrupted()) {
            Reply reply = transport.get(path);
            if (!running) return null;
            if (reply.status() == 401 || reply.status() == 403) {
                running = false;
                logger.warn("Discord inbound disabled: HTTP {}", reply.status());
                return null;
            }
            if (reply.status() == 429) {
                long wait = pollMillis;
                try {
                    double seconds = JsonParser.parseString(reply.body()).getAsJsonObject().get("retry_after").getAsDouble();
                    if (Double.isFinite(seconds) && seconds >= 0)
                        wait = Math.max(100, (long) Math.ceil(seconds * 1000));
                } catch (RuntimeException ignored) { /* Fall back to the normal polling period. */ }
                sleeper.sleep(wait);
                continue;
            }
            if (reply.status() < 200 || reply.status() >= 300) throw new IOException("HTTP failure");
            return JsonParser.parseString(reply.body());
        }
        return null;
    }

    static Line line(JsonObject message, String selfId) {
        if (!message.has("author") || !message.get("author").isJsonObject()
                || (message.has("webhook_id") && !message.get("webhook_id").isJsonNull())) return null;
        JsonObject author = message.getAsJsonObject("author");
        String authorId = id(author);
        if (authorId == null || authorId.equals(selfId) || "true".equals(string(author, "bot"))) return null;
        String type = string(message, "type");
        if (!"0".equals(type) && !"19".equals(type)) return null;
        String name = clean(string(author, "global_name"));
        if (name.isEmpty()) name = clean(string(author, "username"));
        if (name.isEmpty()) return null;
        String content = clean(string(message, "content"));
        if (content.isEmpty()) {
            if (hasItems(message, "attachments")) content = "[画像]";
            else if (hasItems(message, "sticker_items") || hasItems(message, "stickers")) content = "[スタンプ]";
            else return null;
        }
        return new Line(name, content);
    }

    static String clean(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (c == '§') return;
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029)
                out.append(' ');
            else out.appendCodePoint(c);
        });
        String cleaned = out.toString().strip();
        // Count Unicode characters, never split a surrogate pair. The ellipsis follows the 256-character excerpt.
        return cleaned.codePointCount(0, cleaned.length()) > 256
                ? cleaned.substring(0, cleaned.offsetByCodePoints(0, 256)) + "…" : cleaned;
    }

    private static boolean hasItems(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonArray() && !object.getAsJsonArray(key).isEmpty();
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static String id(JsonObject object) {
        String value = string(object, "id");
        return value != null && value.matches("[0-9]{1,20}") ? value : null;
    }

    @Override public void close() {
        running = false;
        worker.shutdownNow();
    }

    private static final class RestTransport implements Transport {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        private final String token;

        RestTransport(String token) { this.token = token; }

        public Reply get(String path) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://discord.com/api/v10" + path))
                    .timeout(Duration.ofSeconds(2)).header("Authorization", "Bot " + token)
                    .header("User-Agent", "DomChat/1.3.1").GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.body());
        }
    }
}
