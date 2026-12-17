package net.domchat.proxy;

import org.slf4j.Logger;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import java.util.function.BooleanSupplier;

/** One memory-only outbound worker; retries never outlive the 30-second queue TTL. */
final class DiscordRestSender implements AutoCloseable {
    static final long TTL = TimeUnit.SECONDS.toNanos(30), DEDUPE_TTL = TimeUnit.SECONDS.toNanos(60);
    record Presence(String name, int color) {
        Presence {
            if (name.length() > 256) {
                int end = Character.isHighSurrogate(name.charAt(255)) ? 255 : 256;
                name = name.substring(0, end);
            }
        }
    }
    record Item(UUID id, String nonce, String content, String webhookContent, String username, UUID player, long at,
                Presence presence) {
        Item(UUID id, String nonce, String content, String webhookContent, String username, UUID player, long at) {
            this(id, nonce, content, webhookContent, username, player, at, null);
        }
        Item(UUID id, String nonce, String content, long at) {
            this(id, nonce, content, content, "Steve", new UUID(1, 0), at);
        }
    }
    record Reply(int status, long retryMillis, boolean webhookInvalidated) {
        Reply(int status, long retryMillis) { this(status, retryMillis, false); }
    }
    interface Transport {
        Reply send(Item item) throws Exception;
        default Reply send(Item item, BooleanSupplier active) throws Exception {
            return active.getAsBoolean() ? send(item) : new Reply(204, 0);
        }
    }
    interface TimeSource {
        long nanoTime();
        void sleepNanos(long nanos) throws InterruptedException;
    }
    private static final TimeSource SYSTEM_TIME = new TimeSource() {
        public long nanoTime() { return System.nanoTime(); }
        public void sleepNanos(long nanos) throws InterruptedException { TimeUnit.NANOSECONDS.sleep(nanos); }
    };
    private final ArrayBlockingQueue<Item> queue = new ArrayBlockingQueue<>(1000);
    private final Map<UUID, Long> seen = new LinkedHashMap<>();
    private final Logger logger;
    private final Transport transport;
    private final TimeSource time;
    // Worker-owned deadline for the single Discord route, independent of the current item TTL.
    private long nextAllowedAt;
    private volatile boolean running = true;
    private final ExecutorService worker;

    DiscordRestSender(String token, String channelId, boolean webhook, Logger logger) {
        this(outbound(token, channelId, webhook, logger, DiscordWebhook.http()), logger, true);
    }
    DiscordRestSender(Transport transport, Logger logger, boolean start) {
        this(transport, logger, start, SYSTEM_TIME);
    }
    DiscordRestSender(Transport transport, Logger logger, boolean start, TimeSource time) {
        this.transport = transport; this.logger = logger; this.time = time;
        nextAllowedAt = time.nanoTime();
        worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "domchat-discord-outbound"); t.setDaemon(true); return t; });
        if (start) worker.submit(this::loop);
    }
    boolean offer(PublicPayload payload, String content) {
        return offer(payload, content, content, "Steve");
    }
    boolean offer(PublicPayload payload, String content, String webhookContent, String username) {
        return offer(payload, content, webhookContent, username, null);
    }
    private synchronized boolean offer(PublicPayload payload, String content, String webhookContent, String username,
                                       Presence presence) {
        long now = time.nanoTime();
        seen.entrySet().removeIf(e -> now - e.getValue() >= DEDUPE_TTL);
        if (!running || seen.containsKey(payload.id())) return false;
        if (seen.size() >= 20000 || !queue.offer(new Item(payload.id(), payload.nonce(), content, webhookContent, username, payload.player(), now, presence))) return false;
        seen.put(payload.id(), now); return true;
    }
    boolean offerText(UUID player, String username, String content, String webhookContent) {
        return offer(new PublicPayload(UUID.randomUUID(), player, content), content, webhookContent, username);
    }
    boolean offerPresence(UUID player, String username, String name, boolean joined) {
        return offer(new PublicPayload(UUID.randomUUID(), player, ""), "", "", username,
                new Presence(name, joined ? 0x00FF00 : 0xFF0000));
    }
    /** 死亡文。入退出と同じ埋め込みで、色だけ変える（1.4.0）。 */
    boolean offerDeath(UUID id, UUID player, String username, String name) {
        return offer(new PublicPayload(id, player, ""), "", "", username, new Presence(name, 0x808080));
    }
    int queued() { return queue.size(); }
    void loop() {
        while (running) {
            try {
                Item item = queue.poll(1, TimeUnit.SECONDS);
                if (item != null) deliver(item);
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); return; }
        }
    }
    void deliver(Item item) throws InterruptedException {
        while (running && !Thread.currentThread().isInterrupted()) {
            long now = time.nanoTime();
            long remaining = TTL - (now - item.at());
            if (remaining <= 0) return;
            long wait = nextAllowedAt - now;
            if (wait > 0) {
                // Drop this expiring item but retain the route's deadline for every later item.
                if (wait >= remaining) return;
                time.sleepNanos(wait);
                continue; // recheck cancellation, expiry, and the deadline before HTTP
            }
            if (!running || Thread.currentThread().isInterrupted()) return;
            long delay;
            try {
                Reply reply = transport.send(item, () -> running && !Thread.currentThread().isInterrupted()
                        && time.nanoTime() - item.at() < TTL);
                if (reply.webhookInvalidated()) return; // next queued message resolves the webhook again
                if (reply.status() >= 200 && reply.status() < 300) return;
                if (reply.status() == 401 || reply.status() == 403) {
                    disable(reply.status()); return;
                }
                if (reply.status() == 429) {
                    // No known retry deadline: stop the entire route instead of probing with later items.
                    if (reply.retryMillis() < 0) { disable(429); return; }
                    delay = Math.max(100, reply.retryMillis());
                } else if (reply.status() >= 500) delay = 1000;
                else { logger.warn("Discord public relay discarded a message: HTTP {}", reply.status()); return; }
            } catch (InterruptedException e) { throw e; }
            catch (Exception ignored) { delay = 1000; } // never print body, request, token, or message
            // Saturate unreasonable remote values before adding to monotonic time; differences remain wrap-safe.
            long delayNanos = Math.min(TimeUnit.MILLISECONDS.toNanos(delay), Long.MAX_VALUE / 4);
            nextAllowedAt = time.nanoTime() + delayNanos;
        }
    }
    private void disable(int status) {
        running = false; queue.clear(); logger.warn("Discord public relay disabled: HTTP {}", status);
    }
    @Override public void close() { running = false; queue.clear(); worker.shutdownNow(); synchronized (this) { seen.clear(); } }

    static Transport outbound(String token, String channelId, boolean webhook, Logger logger, DiscordWebhook.Http http) {
        DiscordAvatar avatar = new DiscordAvatar(http);
        Transport bot = new RestTransport(token, channelId, http, avatar);
        return webhook ? new DiscordWebhook(token, channelId, bot, avatar, logger, http) : bot;
    }

    private static final class RestTransport implements Transport {
        private final DiscordWebhook.Http http;
        private final String token;
        private final URI endpoint;
        private final DiscordAvatar avatar;
        RestTransport(String token, String channelId, DiscordWebhook.Http http, DiscordAvatar avatar) {
            this.http = http;
            this.avatar = avatar;
            if (!channelId.matches("[0-9]{17,20}")) throw new IllegalArgumentException("channel");
            this.token = token;
            this.endpoint = URI.create("https://discord.com/api/v10/channels/" + channelId + "/messages");
        }
        public Reply send(Item item) throws Exception {
            return send(item, () -> true);
        }
        public Reply send(Item item, BooleanSupplier active) throws Exception {
            if (!active.getAsBoolean()) return new Reply(204, 0);
            String embeds = "";
            if (item.presence() != null) {
                String face = avatar.url(item.player());
                if (!active.getAsBoolean()) return new Reply(204, 0);
                embeds = ",\"embeds\":[{\"color\":" + item.presence().color()
                        + ",\"author\":{\"name\":" + PublicPayload.json(item.presence().name())
                        + ",\"icon_url\":" + PublicPayload.json(face) + "}}]";
            }
            String body = "{\"content\":" + PublicPayload.json(item.presence() == null ? item.content() : "")
                    + embeds + ",\"nonce\":" + PublicPayload.json(item.nonce())
                    + ",\"enforce_nonce\":true,\"tts\":false,\"allowed_mentions\":{\"parse\":[],\"replied_user\":false}}";
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(2)).header("Authorization", "Bot " + token)
                    .header("Content-Type", "application/json").header("User-Agent", "DomChat/1.3.1")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            return reply(http.exchange(request));
        }
    }

    static Reply reply(DiscordWebhook.Response response) {
        long delay = -1;
        if (response.status() == 429) {
            Matcher m = Pattern.compile("\"retry_after\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").matcher(response.body());
            if (m.find()) delay = (long)Math.ceil(Double.parseDouble(m.group(1)) * 1000);
        }
        return new Reply(response.status(), delay);
    }
}
