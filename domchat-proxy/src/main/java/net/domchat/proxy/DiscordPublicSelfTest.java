package net.domchat.proxy;
import org.slf4j.LoggerFactory;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import com.google.gson.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class DiscordPublicSelfTest {
    private static final String CHANNEL = "123456789012345678";
    private static int checks;
    private static void check(boolean yes) { checks++; if (!yes) throw new AssertionError("check " + checks); }
    private static byte[] wire(UUID id, UUID player, String text) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try(var o = new DataOutputStream(bytes)) { o.writeByte(1);o.writeLong(id.getMostSignificantBits());o.writeLong(id.getLeastSignificantBits());o.writeLong(player.getMostSignificantBits());o.writeLong(player.getLeastSignificantBits());o.writeUTF(text); }
        return bytes.toByteArray();
    }
    private static final class FakeTime implements DiscordRestSender.TimeSource {
        long now; Runnable duringWait;
        final List<Long> waits = new ArrayList<>();
        public long nanoTime() { return now; }
        public void sleepNanos(long nanos) {
            if (nanos <= 0) throw new AssertionError("invalid sleep");
            waits.add(nanos); now += nanos;
            if (duringWait != null) { Runnable callback = duringWait; duringWait = null; callback.run(); }
        }
        void seconds(long value) { now = java.util.concurrent.TimeUnit.SECONDS.toNanos(value); }
    }
    @SuppressWarnings("unchecked")
    private static void deliverQueued(DiscordRestSender sender) throws Exception {
        // Drain the actual bounded queue through the same deliver path as the production worker.
        var field = DiscordRestSender.class.getDeclaredField("queue"); field.setAccessible(true);
        var queue = (java.util.concurrent.ArrayBlockingQueue<DiscordRestSender.Item>)field.get(sender);
        DiscordRestSender.Item item = queue.poll();
        if (item == null) throw new AssertionError("fixture queue empty");
        sender.deliver(item);
    }
    private static PublicPayload utterance(UUID player) { return new PublicPayload(UUID.randomUUID(), player, "fixture"); }
    private static DiscordRestSender.Item item(PublicPayload payload, long at) {
        return new DiscordRestSender.Item(payload.id(), payload.nonce(), "fixture", at);
    }
    private static void globalBackoffFixtures(org.slf4j.Logger log, UUID player) throws Exception {
        FakeTime time = new FakeTime(); List<Long> calls = new ArrayList<>();
        try (var sender = new DiscordRestSender(i -> {
            calls.add(time.nanoTime()); return new DiscordRestSender.Reply(calls.size() == 1 ? 429 : 200, 60000);
        }, log, false, time)) {
            check(sender.offer(utterance(player), "first")); check(sender.offer(utterance(player), "next"));
            deliverQueued(sender); check(calls.equals(List.of(0L))); // 60s deadline exceeds first 30s TTL
            deliverQueued(sender); check(calls.size() == 1); // next queued item MUST NOT probe HTTP
            for (int i = 0; i < 1000; i++) check(sender.offer(utterance(player), "bounded"));
            check(!sender.offer(utterance(player), "overflow")); check(sender.queued() == 1000);
            time.seconds(31);
            for (int i = 0; i < 1000; i++) deliverQueued(sender);
            check(sender.queued() == 0); check(calls.size() == 1); // queued history expires without HTTP
            time.seconds(35); check(sender.offer(utterance(player), "fresh")); deliverQueued(sender);
            check(calls.equals(List.of(0L, java.util.concurrent.TimeUnit.SECONDS.toNanos(60))));
            check(time.waits.equals(List.of(java.util.concurrent.TimeUnit.SECONDS.toNanos(25))));
        }
        FakeTime unknownTime = new FakeTime(); AtomicInteger unknownCalls = new AtomicInteger();
        try (var sender = new DiscordRestSender(i -> {
            unknownCalls.incrementAndGet(); return new DiscordRestSender.Reply(429, -1);
        }, log, false, unknownTime)) {
            check(sender.offer(utterance(player), "unknown")); check(sender.offer(utterance(player), "next"));
            deliverQueued(sender); check(unknownCalls.get() == 1); check(sender.queued() == 0);
            check(!sender.offer(utterance(player), "disabled"));
            sender.deliver(item(utterance(player), unknownTime.now)); check(unknownCalls.get() == 1);
        }
        FakeTime shortTime = new FakeTime(); List<Long> shortCalls = new ArrayList<>(); List<String> nonces = new ArrayList<>();
        try (var sender = new DiscordRestSender(i -> {
            shortCalls.add(shortTime.now); nonces.add(i.nonce());
            return new DiscordRestSender.Reply(shortCalls.size() == 1 ? 429 : 200, 250);
        }, log, false, shortTime)) {
            sender.deliver(item(utterance(player), 0));
            check(shortCalls.equals(List.of(0L, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(250))));
            check(nonces.size() == 2 && nonces.get(0).equals(nonces.get(1)));
        }
        FakeTime cancelTime = new FakeTime(); AtomicInteger cancelCalls = new AtomicInteger();
        try (var sender = new DiscordRestSender(i -> {
            cancelCalls.incrementAndGet(); return new DiscordRestSender.Reply(429, 31000);
        }, log, false, cancelTime)) {
            sender.deliver(item(utterance(player), 0)); check(cancelCalls.get() == 1);
            cancelTime.seconds(2); cancelTime.duringWait = sender::close;
            sender.deliver(item(utterance(player), cancelTime.now));
            check(cancelCalls.get() == 1); check(!sender.offer(utterance(player), "closed"));
        }
        FakeTime failureTime = new FakeTime(); List<Long> failureCalls = new ArrayList<>();
        try (var sender = new DiscordRestSender(i -> {
            failureCalls.add(failureTime.now); return new DiscordRestSender.Reply(failureCalls.size() == 1 ? 503 : 200, 0);
        }, log, false, failureTime)) {
            sender.deliver(item(utterance(player), -java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(29500)));
            check(failureCalls.size() == 1); // insufficient item TTL does not erase route retry delay
            sender.deliver(item(utterance(player), failureTime.now));
            check(failureCalls.equals(List.of(0L, java.util.concurrent.TimeUnit.SECONDS.toNanos(1))));
        }
        System.out.println("Global-backoff time-fake PASS: long429 retains60s across expired items/overflow; fresh waits25s; unknown429 stops; close during wait cancels final HTTP; 503 keeps1s");
    }

    private static ProxyConfig config(Map<String, Object> discord) throws Exception {
        Path dir = Files.createTempDirectory("domchat-discord-config-");
        Path file = dir.resolve("config.yml");
        try {
            Files.writeString(file, new org.yaml.snakeyaml.Yaml().dump(Map.of(
                    "discord", discord, "ignored-servers", List.of("queue"))));
            return ProxyConfig.load(dir, LoggerFactory.getLogger("discord-selftest"));
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(dir); }
    }

    private static JsonObject message(int id, String content) {
        JsonObject author = new JsonObject();
        author.addProperty("id", "42"); author.addProperty("username", "fallback");
        author.addProperty("global_name", "Discord name"); author.addProperty("bot", false);
        JsonObject message = new JsonObject();
        message.addProperty("id", Integer.toString(id)); message.addProperty("type", 0);
        message.addProperty("content", content); message.add("author", author);
        return message;
    }
    private static DiscordInbound.Reply response(Object body) {
        return new DiscordInbound.Reply(200, body.toString());
    }
    private static JsonArray batch(JsonObject... messages) {
        JsonArray result = new JsonArray(); for (var message : messages) result.add(message); return result;
    }
    private static DiscordInbound inbound(DiscordInbound.Transport transport, List<String> lines,
                                          org.slf4j.Logger log, DiscordInbound.Sleeper sleeper) {
        return new DiscordInbound(transport, CHANNEL, (name, text) -> lines.add(name + ": " + text),
                log, 2, sleeper, () -> 1420070400000L + 1000, false);
    }

    private static void discordFixtures(org.slf4j.Logger log, ProxyConfig config) throws Exception {
        Map<String, Object> settings = new LinkedHashMap<>(Map.of("enabled", true, "channel-id", CHANNEL,
                "servers", List.of("MAIN", "hub", "halloween", "queue")));
        ProxyConfig custom = config(settings);
        check(custom.discord().enabled()); check(custom.discordServer("Main"));
        check(custom.discordServer("halloween")); check(!custom.discordServer("sigen"));
        check(!custom.discordServer("queue")); check(!config(Map.of()).discord().enabled());
        for (String channel : List.of("1".repeat(16), "1".repeat(21), "1234567890123456x", "000000000000000000/")) {
            settings.put("channel-id", channel); check(!config(settings).discord().enabled());
        }
        for (String channel : List.of("1".repeat(17), "1".repeat(20))) {
            settings.put("channel-id", channel); check(config(settings).discord().enabled());
        }
        settings.put("channel-id", CHANNEL);
        for (int seconds : List.of(-10, 0, 1, 2, 30, 31, Integer.MAX_VALUE)) {
            settings.put("poll-seconds", seconds);
            check(config(settings).discord().pollSeconds() == Math.max(1, Math.min(30, seconds)));
        }
        for (Object broken : List.of("2", false, 2.5, List.of(2))) {
            settings.put("poll-seconds", broken); check(!config(settings).discord().enabled());
        }
        settings.remove("poll-seconds"); settings.put("inbound", "true");
        check(!config(settings).discord().enabled()); settings.remove("inbound");
        settings.put("servers", "main"); check(!config(settings).discord().enabled());
        settings.put("servers", List.of("main", "")); check(!config(settings).discord().enabled());
        settings.put("servers", List.of("main", "halloween"));

        check(PublicPayload.display(config, "HALLOWEEN", "Test_User", "hello").equals("[halloween] Test\\_User: hello"));
        check(PublicPayload.presence(config, "MAIN", "Test_User", true).equals("[main] Test_User がサーバーに参加しました"));
        check(PublicPayload.presence(config, "hub", "Test_User", false).equals("[hub] Test_User がサーバーから退出しました"));
        try { PublicPayload.display(custom, "sigen", "Steve", "hidden"); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { checks++; }
        try (var sender = new DiscordRestSender(i -> new DiscordRestSender.Reply(200, 0), log, false)) {
            DiscordPublicRelay relay = new DiscordPublicRelay(custom, sender);
            relay.presence("main", new UUID(1, 2), "Test_User", true); relay.presence("halloween", new UUID(1, 2), "Test_User", false);
            relay.presence("sigen", new UUID(1, 2), "Test_User", true); relay.presence("queue", new UUID(1, 2), "Test_User", true);
            check(sender.queued() == 2);
            check(sender.offerText(new UUID(1, 2), "Steve", "standalone", "standalone")); check(sender.offerText(new UUID(1, 2), "Steve", "standalone", "standalone")); check(sender.queued() == 4);
        }
        settings.put("presence", false);
        try (var sender = new DiscordRestSender(i -> new DiscordRestSender.Reply(200, 0), log, false)) {
            new DiscordPublicRelay(config(settings), sender).presence("main", new UUID(1, 2), "Steve", true);
            check(sender.queued() == 0);
        }

        Path secrets = Files.createTempDirectory("domchat-discord-token-");
        Path tokenFile = secrets.resolve("discord.token");
        try {
            Files.writeString(tokenFile, "fixture-only\n"); check(DiscordPublicRelay.token(secrets).equals("fixture-only"));
            for (String invalid : List.of("", "\n", "line1\nline2", "with space")) {
                Files.writeString(tokenFile, invalid);
                try { DiscordPublicRelay.token(secrets); throw new AssertionError(); }
                catch (IOException expected) { checks++; }
            }
        } finally { Files.deleteIfExists(tokenFile); Files.deleteIfExists(secrets); }

        JsonObject message = message(101, "hello");
        check(DiscordInbound.line(message, "99").equals(new DiscordInbound.Line("Discord name", "hello")));
        check(DiscordInbound.line(message, "42") == null);
        message.getAsJsonObject("author").addProperty("bot", true); check(DiscordInbound.line(message, "99") == null);
        message.getAsJsonObject("author").addProperty("bot", false);
        message.addProperty("webhook_id", "123"); check(DiscordInbound.line(message, "99") == null); message.remove("webhook_id");
        for (int type : List.of(1, 6, 7, 18, 20)) {
            message.addProperty("type", type); check(DiscordInbound.line(message, "99") == null);
        }
        message.addProperty("type", 19); check(DiscordInbound.line(message, "99") != null);
        message.getAsJsonObject("author").add("global_name", JsonNull.INSTANCE);
        check(DiscordInbound.line(message, "99").name().equals("fallback"));
        check(DiscordInbound.clean(" \nhello\r\n§cworld\t\u0000\u202e! ").equals("hello  cworld   !"));
        check(DiscordInbound.clean("x".repeat(256)).length() == 256);
        check(DiscordInbound.clean("x".repeat(257)).equals("x".repeat(256) + "…"));
        check(DiscordInbound.clean("😀".repeat(257)).equals("😀".repeat(256) + "…"));
        message.addProperty("content", " \n§ "); check(DiscordInbound.line(message, "99") == null);
        message.add("attachments", JsonParser.parseString("[{}]"));
        check(DiscordInbound.line(message, "99").message().equals("[画像]")); message.remove("attachments");
        message.add("sticker_items", JsonParser.parseString("[{}]"));
        check(DiscordInbound.line(message, "99").message().equals("[スタンプ]")); message.remove("sticker_items");
        message.add("stickers", JsonParser.parseString("[{}]"));
        check(DiscordInbound.line(message, "99").message().equals("[スタンプ]"));
        message.addProperty("content", "caption"); check(DiscordInbound.line(message, "99").message().equals("caption"));

        Formats formats = new Formats(config);
        Component rendered = formats.discord("&cName%message%", "&aBody%player%");
        check(PlainTextComponentSerializer.plainText().serialize(rendered)
                .equals("[Discord] <&cName%message%> &aBody%player%"));
        check(rendered.children().stream().filter(c -> c instanceof net.kyori.adventure.text.TextComponent t
                && (t.content().equals("&cName%message%") || t.content().equals("&aBody%player%")))
                .allMatch(c -> c.color() == null && !c.hasDecoration(net.kyori.adventure.text.format.TextDecoration.OBFUSCATED)));
        settings.put("inbound-format", "%message% / &b%player% / %message%");
        check(PlainTextComponentSerializer.plainText().serialize(new Formats(config(settings)).discord("&cName", "&aBody"))
                .equals("&aBody / &cName / &aBody"));

        inboundFixtures(log);
        System.out.println("Discord 1.3 fixtures PASS: config/servers, presence/escaping, token file, inbound filters/text/format, startup/paging/429/auth/close; external requests=0");
    }

    private static void inboundFixtures(org.slf4j.Logger log) throws Exception {
        List<String> paths = new ArrayList<>(), lines = new ArrayList<>(); List<Long> waits = new ArrayList<>();
        ArrayDeque<DiscordInbound.Reply> replies = new ArrayDeque<>();
        replies.add(response("{\"id\":\"99\"}")); replies.add(response(batch(message(100, "history"))));
        JsonArray full = new JsonArray();
        for (int id = 150; id >= 101; id--) full.add(message(id, "message" + id));
        replies.add(response(full));
        JsonObject bot = message(153, "hidden"); bot.getAsJsonObject("author").addProperty("bot", true);
        replies.add(response(batch(message(152, "last"), bot)));
        replies.add(response(new JsonArray()));
        try (var receiver = inbound(path -> { paths.add(path); return replies.remove(); }, lines, log, waits::add)) {
            receiver.pollOnce(); check(lines.isEmpty());
            check(paths.equals(List.of("/users/@me", "/channels/" + CHANNEL + "/messages?limit=1")));
            receiver.pollOnce(); check(lines.size() == 51);
            check(lines.getFirst().equals("Discord name: message101")); check(lines.get(49).equals("Discord name: message150"));
            check(lines.getLast().equals("Discord name: last"));
            check(paths.get(2).endsWith("after=100&limit=50")); check(paths.get(3).endsWith("after=150&limit=50"));
            receiver.pollOnce(); check(paths.getLast().endsWith("after=153&limit=50"));
            receiver.close(); receiver.pollOnce(); check(paths.size() == 5); check(replies.isEmpty());
        }
        paths.clear(); lines.clear();
        replies.add(new DiscordInbound.Reply(429, "{\"retry_after\":0.25}"));
        replies.add(response("{\"id\":\"99\"}")); replies.add(response(new JsonArray()));
        replies.add(new DiscordInbound.Reply(503, "fixture-not-logged")); replies.add(response(batch(message(101, "old"))));
        try (var receiver = inbound(path -> { paths.add(path); return replies.remove(); }, lines, log, waits::add)) {
            receiver.pollOnce(); check(waits.equals(List.of(250L))); check(lines.isEmpty());
            try { receiver.pollOnce(); throw new AssertionError(); } catch (IOException expected) { checks++; }
            check(paths.getLast().endsWith("after=4194304000&limit=50"));
            receiver.pollOnce(); check(lines.isEmpty()); check(replies.isEmpty());
        }
        for (int status : List.of(401, 403)) {
            AtomicInteger calls = new AtomicInteger();
            try (var receiver = inbound(path -> { calls.incrementAndGet(); return new DiscordInbound.Reply(status, "fixture-not-logged"); },
                    lines, log, waits::add)) {
                receiver.pollOnce(); receiver.pollOnce(); check(calls.get() == 1);
            }
        }
        AtomicInteger calls = new AtomicInteger(); DiscordInbound[] holder = new DiscordInbound[1];
        try (var receiver = inbound(path -> { calls.incrementAndGet(); return new DiscordInbound.Reply(429, "{\"retry_after\":10}"); },
                lines, log, millis -> holder[0].close())) {
            holder[0] = receiver; receiver.pollOnce(); check(calls.get() == 1);
        }

        var waiting = new java.util.concurrent.CountDownLatch(1);
        var stopped = new java.util.concurrent.CountDownLatch(1);
        var thread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        try (var receiver = new DiscordInbound(path -> {
            Thread previous = thread.getAndSet(Thread.currentThread());
            if (previous != null && previous != Thread.currentThread()) throw new AssertionError("multiple workers");
            return path.equals("/users/@me") ? response("{\"id\":\"99\"}") : response(new JsonArray());
        }, CHANNEL, (name, text) -> { throw new AssertionError("startup replay"); }, log, 2, millis -> {
            waiting.countDown();
            try { Thread.sleep(60000); } finally { stopped.countDown(); }
        }, () -> 1420070401000L, true)) {
            check(waiting.await(2, java.util.concurrent.TimeUnit.SECONDS));
            check(thread.get().isDaemon()); check(thread.get().getName().equals("domchat-discord-inbound"));
            receiver.close(); check(stopped.await(2, java.util.concurrent.TimeUnit.SECONDS));
        }
    }
    private static String requestBody(java.net.http.HttpRequest request) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var complete = new java.util.concurrent.CompletableFuture<String>();
        request.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            public void onNext(java.nio.ByteBuffer buffer) {
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk);
            }
            public void onError(Throwable error) { complete.completeExceptionally(error); }
            public void onComplete() { complete.complete(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)); }
        });
        return complete.get(2, java.util.concurrent.TimeUnit.SECONDS);
    }
    private static String hook(String id, String token) {
        return "{\"name\":\"domchat\",\"type\":1,\"id\":\"" + id + "\",\"token\":\"" + token + "\"}";
    }
    private static final class FakeHttp implements DiscordWebhook.Http {
        final List<java.net.http.HttpRequest> requests = new ArrayList<>();
        final ArrayDeque<DiscordWebhook.Response> replies = new ArrayDeque<>();
        Runnable afterRequest;
        FakeHttp add(int status, String body) { replies.add(new DiscordWebhook.Response(status, body)); return this; }
        public DiscordWebhook.Response exchange(java.net.http.HttpRequest request) {
            requests.add(request);
            if (afterRequest != null) afterRequest.run();
            if (replies.isEmpty()) throw new AssertionError("unexpected HTTP");
            return replies.remove();
        }
    }
    private static void webhookFixtures(org.slf4j.Logger log, ProxyConfig config) throws Exception {
        UUID javaId = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
        UUID bedrock = new UUID(0, -1);
        var payload = new PublicPayload(UUID.randomUUID(), javaId, "hello **world** @everyone");
        String botText = PublicPayload.display(config, "main", "Test_User", payload.message());
        String chat = PublicPayload.webhookContent(payload.message());
        var item = new DiscordRestSender.Item(payload.id(), payload.nonce(), botText, chat, ".NAOTA1510", javaId, 0);
        check(config.discord().webhook());
        var settings = new LinkedHashMap<String,Object>(Map.of("enabled", true, "channel-id", CHANNEL,
                "servers", List.of("main"), "webhook", false));
        check(!config(settings).discord().webhook());
        settings.put("webhook", "true"); check(!config(settings).discord().enabled());
        check(DiscordWebhook.username("DisCORD_Discorddiscord").equals("dísc0rd_dísc0rddísc0rd"));
        check(DiscordWebhook.username(".NAOTA1510").equals(".NAOTA1510"));
        check(DiscordWebhook.username("").length() >= 1);
        check(DiscordWebhook.username(" ").length() >= 1);
        check(DiscordWebhook.username("x").equals("x"));
        check(DiscordWebhook.username("x".repeat(80)).length() == 80);
        check(DiscordWebhook.username("x".repeat(81)).length() == 80);
        check(DiscordWebhook.username("😀".repeat(81)).codePointCount(0, 160) == 80);
        check(chat.equals("hello \\*\\*world\\*\\* @\u200beveryone"));
        for (String text : List.of("x".repeat(2001), "😀".repeat(1500), "*".repeat(1500), "x".repeat(1998) + "\\more")) {
            String clipped = PublicPayload.webhookContent(text);
            check(clipped.length() <= 2000); check(clipped.endsWith("…"));
            check(!Character.isHighSurrogate(clipped.charAt(clipped.length() - 2)));
            check(clipped.charAt(clipped.length() - 2) != '\\');
        }
        FakeHttp existing = new FakeHttp().add(200, "[" + hook("11", "fixture-secret") + "]")
                .add(204, "").add(204, "");
        var transport = DiscordRestSender.outbound("fixture-bot", CHANNEL, true, log, existing);
        check(existing.requests.isEmpty()); // construction never performs network I/O
        check(transport.send(item).status() == 204); check(transport.send(item).status() == 204);
        check(existing.requests.size() == 3);
        check(existing.requests.getFirst().method().equals("GET"));
        check(existing.requests.getFirst().uri().getPath().equals("/api/v10/channels/" + CHANNEL + "/webhooks"));
        check(existing.requests.getFirst().headers().firstValue("Authorization").orElseThrow().equals("Bot fixture-bot"));
        var sent = existing.requests.get(1);
        check(sent.method().equals("POST")); check(sent.uri().getPath().equals("/api/v10/webhooks/11/fixture-secret"));
        check(sent.uri().getQuery().equals("wait=false")); check(sent.headers().firstValue("Authorization").isEmpty());
        JsonObject body = JsonParser.parseString(requestBody(sent)).getAsJsonObject();
        check(body.get("content").getAsString().equals(chat)); check(body.get("username").getAsString().equals(".NAOTA1510"));
        check(body.get("avatar_url").getAsString().equals("https://mc-heads.net/avatar/550e8400e29b41d4a716446655440000/128"));
        check(body.getAsJsonObject("allowed_mentions").getAsJsonArray("parse").isEmpty());
        check(sent.headers().firstValue("User-Agent").orElseThrow().equals("DomChat/1.3.1"));
        check(sent.timeout().orElseThrow().equals(java.time.Duration.ofSeconds(2)));

        FakeHttp create = new FakeHttp().add(200, "[{\"name\":\"other\",\"type\":1}, {\"name\":\"domchat\",\"type\":2}]")
                .add(200, hook("12", "fixture-created")).add(204, "");
        check(DiscordRestSender.outbound("fixture-bot", CHANNEL, true, log, create).send(item).status() == 204);
        check(create.requests.size() == 3); check(create.requests.get(1).method().equals("POST"));
        check(requestBody(create.requests.get(1)).equals("{\"name\":\"domchat\"}"));
        for (int status : List.of(404, 401)) {
            FakeHttp renew = new FakeHttp().add(200, "[" + hook("13", "fixture-old") + "]").add(status, "secret-response")
                    .add(200, "[]").add(200, hook("14", "fixture-new")).add(204, "");
            FakeTime time = new FakeTime();
            try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, true, log, renew), log, false, time)) {
                check(sender.offer(payload, botText, chat, "Steve")); deliverQueued(sender);
                check(renew.requests.size() == 2);
                check(sender.offer(utterance(javaId), botText, chat, "Steve")); deliverQueued(sender);
                check(renew.requests.size() == 5);
                check(renew.requests.getLast().uri().getPath().endsWith("/14/fixture-new"));
            }
        }
        List<String> logs = new ArrayList<>();
        org.slf4j.Logger captured = (org.slf4j.Logger)java.lang.reflect.Proxy.newProxyInstance(
                org.slf4j.Logger.class.getClassLoader(), new Class<?>[]{org.slf4j.Logger.class}, (proxy, method, args) -> {
                    if (method.getName().equals("warn")) logs.add(Arrays.deepToString(args));
                    return method.getReturnType() == boolean.class ? false : null;
                });
        for (int status : List.of(401, 403)) for (boolean onCreate : List.of(false, true)) {
            FakeHttp denied = new FakeHttp();
            if (onCreate) denied.add(200, "[]");
            denied.add(status, "https://discord.com/fixture-secret").add(200, "").add(200, "");
            var fallback = DiscordRestSender.outbound("fixture-bot", CHANNEL, true, captured, denied);
            int before = logs.size();
            check(fallback.send(item).status() == 200); check(fallback.send(item).status() == 200);
            check(logs.size() == before + 1);
            check(denied.requests.getLast().uri().getPath().endsWith("/messages"));
            check(JsonParser.parseString(requestBody(denied.requests.getLast())).getAsJsonObject().get("content").getAsString().equals(botText));
        }
        FakeHttp bot = new FakeHttp().add(200, "");
        check(DiscordRestSender.outbound("fixture-bot", CHANNEL, false, log, bot).send(item).status() == 200);
        check(bot.requests.size() == 1);
        JsonObject botBody = JsonParser.parseString(requestBody(bot.requests.getFirst())).getAsJsonObject();
        check(botBody.get("content").getAsString().equals("[main] Test\\_User: " + chat));
        check(botBody.get("nonce").getAsString().equals(payload.nonce())); check(botBody.get("enforce_nonce").getAsBoolean());
        check(!botBody.has("username") && !botBody.has("avatar_url"));

        FakeTime skinTime = new FakeTime();
        FakeHttp skinHttp = new FakeHttp().add(200, "{\"texture_id\":\"abc123\"}").add(200, "{\"texture_id\":\"def456\"}");
        DiscordAvatar avatar = new DiscordAvatar(skinHttp, () -> skinTime.now);
        check(avatar.url(javaId).equals("https://mc-heads.net/avatar/550e8400e29b41d4a716446655440000/128"));
        check(skinHttp.requests.isEmpty());
        check(avatar.url(bedrock).equals("https://mc-heads.net/avatar/abc123/128"));
        check(skinHttp.requests.getFirst().uri().toString().equals("https://api.geysermc.org/v2/skin/18446744073709551615"));
        check(skinHttp.requests.getFirst().timeout().orElseThrow().equals(java.time.Duration.ofSeconds(2)));
        skinTime.seconds(3599); check(avatar.url(bedrock).endsWith("/abc123/128")); check(skinHttp.requests.size() == 1);
        skinTime.seconds(3600); check(avatar.url(bedrock).endsWith("/def456/128")); check(skinHttp.requests.size() == 2);
        for (String broken : List.of("{}", "not-json", "{\"texture_id\":null}", "{\"texture_id\":\"../secret\"}")) {
            FakeHttp bad = new FakeHttp().add(200, broken);
            DiscordAvatar badAvatar = new DiscordAvatar(bad);
            check(badAvatar.url(bedrock).equals(DiscordAvatar.STEVE)); check(badAvatar.url(bedrock).equals(DiscordAvatar.STEVE));
            check(bad.requests.size() == 1);
        }
        check(new DiscordAvatar(new FakeHttp().add(503, "secret")).url(bedrock).equals(DiscordAvatar.STEVE));
        check(new DiscordAvatar(request -> { throw new java.net.http.HttpTimeoutException("https://fixture-secret"); })
                .url(bedrock).equals(DiscordAvatar.STEVE));

        presenceFixtures(log, javaId, bedrock);
        // Webhook HTTP failures use exactly the same queue backoff and TTL as Bot HTTP failures.
        for (int status : List.of(429, 503)) {
            FakeTime time = new FakeTime();
            FakeHttp retry = new FakeHttp().add(200, "[" + hook("16", "fixture-retry") + "]")
                    .add(status, "{\"retry_after\":0.25}").add(204, "");
            try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, true, log, retry), log, false, time)) {
                sender.deliver(item); check(retry.requests.size() == 3);
                check(time.waits.equals(List.of(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(status == 429 ? 250 : 1000))));
            }
        }
        FakeTime expiry = new FakeTime();
        FakeHttp slow = new FakeHttp().add(200, "[" + hook("17", "fixture-expired") + "]");
        slow.afterRequest = () -> expiry.seconds(31);
        try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, true, log, slow), log, false, expiry)) {
            sender.deliver(item); check(slow.requests.size() == 1); // no POST after expired management
        }
        DiscordWebhook.Http unsafe = request -> { throw new IOException("https://discord.com/webhooks/fixture-secret fixture-bot"); };
        var sanitized = DiscordRestSender.outbound("fixture-bot", CHANNEL, true, captured, unsafe);
        try { sanitized.send(item); throw new AssertionError(); }
        catch (Exception error) {
            var trace = new StringWriter(); error.printStackTrace(new PrintWriter(trace));
            check(!trace.toString().contains("https://") && !trace.toString().contains("fixture-secret") && !trace.toString().contains("fixture-bot"));
        }
        FakeTime failedTime = new FakeTime();
        try (var sender = new DiscordRestSender(sanitized, captured, false, failedTime)) { sender.deliver(item); }
        check(logs.stream().noneMatch(line -> line.contains("https://") || line.contains("fixture-secret") || line.contains("fixture-bot")));
        check(!new DiscordWebhook.Response(200, "fixture-secret").toString().contains("fixture-secret"));

        JsonObject own = message(102, "hello"); own.addProperty("webhook_id", "11");
        List<String> lines = new ArrayList<>();
        var inboundReplies = new ArrayDeque<>(List.of(response("{\"id\":\"99\"}"), response(batch(message(100, "history"))), response(batch(own))));
        try (var receiver = inbound(path -> inboundReplies.remove(), lines, log, millis -> {})) {
            receiver.pollOnce(); receiver.pollOnce(); check(lines.isEmpty()); check(inboundReplies.isEmpty());
        }
        workerAvatarFixture(log, config, bedrock, false, true);
        workerAvatarFixture(log, config, bedrock, true, true);
        workerAvatarFixture(log, config, bedrock, true, false);
        System.out.println("Webhook 1.3.1 PASS: acquire/create/renew, names, avatars/cache, Bot compatibility, retries/TTL, secret redaction, inbound loop filter; external requests=0");
    }
    private static void presenceFixtures(org.slf4j.Logger log, UUID javaId, UUID bedrock) throws Exception {
        check(new DiscordRestSender.Presence("x".repeat(257), 0).name().length() == 256);
        String clipped = new DiscordRestSender.Presence("x".repeat(255) + "😀", 0).name();
        check(clipped.length() == 255); check(!Character.isHighSurrogate(clipped.charAt(254)));
        for (boolean webhook : List.of(true, false)) {
            ProxyConfig config = config(Map.of("enabled", true, "channel-id", CHANNEL,
                    "servers", List.of("main", "hub"), "webhook", webhook));
            FakeHttp http = new FakeHttp().add(204, "").add(200, "{\"texture_id\":\"presenceface\"}").add(204, "");
            try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, webhook, log, http), log, false)) {
                var relay = new DiscordPublicRelay(config, sender);
                relay.presence("main", javaId, "Test_User", true);
                relay.presence("hub", bedrock, ".DisCORD_User", false);
                check(http.requests.isEmpty()); // queueing never looks up a skin or webhook
                deliverQueued(sender); deliverQueued(sender);
                check(http.requests.size() == 3);
                for (int i : List.of(0, 2)) {
                    var request = http.requests.get(i);
                    check(request.method().equals("POST"));
                    check(request.uri().getPath().equals("/api/v10/channels/" + CHANNEL + "/messages"));
                    check(request.headers().firstValue("Authorization").orElseThrow().equals("Bot fixture-bot"));
                    JsonObject body = JsonParser.parseString(requestBody(request)).getAsJsonObject();
                    check(body.get("content").getAsString().isEmpty());
                    check(!body.has("username") && !body.has("avatar_url"));
                    check(body.getAsJsonObject("allowed_mentions").getAsJsonArray("parse").isEmpty());
                    check(body.get("enforce_nonce").getAsBoolean());
                    check(body.getAsJsonArray("embeds").size() == 1);
                    JsonObject embed = body.getAsJsonArray("embeds").get(0).getAsJsonObject();
                    check(embed.get("color").getAsInt() == (i == 0 ? 0x00FF00 : 0xFF0000));
                    JsonObject author = embed.getAsJsonObject("author");
                    check(author.get("name").getAsString().equals(i == 0
                            ? "[main] Test_User がサーバーに参加しました" : "[hub] .DisCORD_User がサーバーから退出しました"));
                    check(author.get("name").getAsString().length() <= 256);
                    check(author.get("icon_url").getAsString().equals(i == 0
                            ? "https://mc-heads.net/avatar/550e8400e29b41d4a716446655440000/128"
                            : "https://mc-heads.net/avatar/presenceface/128"));
                }
                check(http.requests.stream().noneMatch(r -> r.uri().getPath().contains("webhooks")));
            }
            FakeHttp failed = new FakeHttp().add(503, "skin unavailable").add(204, "");
            try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, webhook, log, failed), log, false)) {
                new DiscordPublicRelay(config, sender).presence("main", bedrock, ".Steve", true);
                deliverQueued(sender);
                JsonObject embed = JsonParser.parseString(requestBody(failed.requests.getLast())).getAsJsonObject()
                        .getAsJsonArray("embeds").get(0).getAsJsonObject();
                check(embed.getAsJsonObject("author").get("icon_url").getAsString().equals(DiscordAvatar.STEVE));
            }
            for (boolean close : List.of(false, true)) {
                FakeTime time = new FakeTime();
                FakeHttp slow = new FakeHttp().add(200, "{\"texture_id\":\"expiredface\"}");
                try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, webhook, log, slow), log, false, time)) {
                    slow.afterRequest = close ? sender::close : () -> time.seconds(31);
                    new DiscordPublicRelay(config, sender).presence("main", bedrock, ".Steve", true);
                    deliverQueued(sender);
                    check(slow.requests.size() == 1); // expiry/close during skin lookup prevents the Bot POST
                    check(slow.requests.getFirst().uri().getHost().equals("api.geysermc.org"));
                }
            }
        }
        System.out.println("Presence embeds PASS: join/quit color, author/name/icon, empty content, Bot with webhook on/off, worker lookup, skin fallback, TTL/close; external requests=0");
    }
    private static void workerAvatarFixture(org.slf4j.Logger log, ProxyConfig config, UUID bedrock,
                                            boolean presence, boolean webhook) throws Exception {
        var lookup = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var delivered = new java.util.concurrent.CountDownLatch(1);
        Thread eventThread = Thread.currentThread();
        var error = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        DiscordWebhook.Http http = request -> {
            try {
                check(Thread.currentThread() != eventThread);
                check(Thread.currentThread().getName().equals("domchat-discord-outbound"));
                if (request.uri().getHost().equals("api.geysermc.org")) {
                    lookup.countDown();
                    if (!release.await(2, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("blocked lookup");
                    return new DiscordWebhook.Response(200, "{\"texture_id\":\"bedrockface\"}");
                }
                if (request.method().equals("GET")) {
                    check(!presence);
                    return new DiscordWebhook.Response(200, "[" + hook("18", "fixture-worker") + "]");
                }
                JsonObject body = JsonParser.parseString(requestBody(request)).getAsJsonObject();
                String face = presence ? body.getAsJsonArray("embeds").get(0).getAsJsonObject()
                        .getAsJsonObject("author").get("icon_url").getAsString() : body.get("avatar_url").getAsString();
                check(face.endsWith("/bedrockface/128"));
                check(request.uri().getPath().equals(presence ? "/api/v10/channels/" + CHANNEL + "/messages"
                        : "/api/v10/webhooks/18/fixture-worker"));
                delivered.countDown(); return new DiscordWebhook.Response(204, "");
            } catch (Throwable failure) { error.set(failure); throw failure; }
        };
        try (var sender = new DiscordRestSender(DiscordRestSender.outbound("fixture-bot", CHANNEL, webhook, log, http), log, true)) {
            if (presence) new DiscordPublicRelay(config, sender).presence("main", bedrock, ".NAOTA1510", true);
            else check(sender.offer(new PublicPayload(UUID.randomUUID(), bedrock, "hello"), "[main] .NAOTA1510: hello", "hello", ".NAOTA1510"));
            check(lookup.await(2, java.util.concurrent.TimeUnit.SECONDS)); // event returned while skin HTTP is blocked
            release.countDown(); check(delivered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            if (error.get() != null) throw new AssertionError(error.get());
        } finally { release.countDown(); }
    }

    public static void main(String[] args) throws Exception {
        ProxyConfig config = config(new LinkedHashMap<>(Map.of("enabled", true, "channel-id", CHANNEL,
                "servers", List.of("main", "hub", "sigen", "halloween"))));
        UUID id = UUID.randomUUID(), player = UUID.randomUUID();
        PublicPayload a = PublicPayload.read(wire(id, player, "hello"));
        check(a.player().equals(player));check(a.nonce().length()==22);
        byte[] bad = wire(id,player,"hello");bad[0]=2;
        try {PublicPayload.read(bad);throw new AssertionError();}catch(IOException expected){checks++;}
        for(String t:List.of("", " ", "/login secret", "x".repeat(4097))) {
            try {PublicPayload.read(wire(id,player,t));throw new AssertionError();}catch(IOException expected){checks++;}
        }
        bad = Arrays.copyOf(wire(id,player,"x"),37);bad[36]=0;
        try {PublicPayload.read(bad);throw new AssertionError();}catch(IOException expected){checks++;}
        String safe=PublicPayload.display(config,"main","Steve","@everyone <@123> **bold**\n[hub] Other: forged\u202e");
        check(!safe.contains("@everyone"));check(!safe.contains("<@123>"));check(!safe.contains("\n"));check(!safe.contains("\u202e"));
        check(safe.startsWith("[main] Steve: "));check(PublicPayload.display(config,"hub","Steve","😀".repeat(3000)).length()<=2000);
        check(PublicPayload.json("\"\\\n").equals("\"\\\"\\\\\\u000a\""));
        var log=LoggerFactory.getLogger(DiscordPublicSelfTest.class);
        try(var sender=new DiscordRestSender(i -> new DiscordRestSender.Reply(200,0),log,false)) {
            check(sender.offer(a,"same"));check(!sender.offer(a,"same"));
            check(sender.offer(new PublicPayload(UUID.randomUUID(),player,"hello"),"same"));
            for(int i=2;i<1000;i++)check(sender.offer(new PublicPayload(UUID.randomUUID(),player,"hello"),"same"));
            check(sender.queued()==1000);check(!sender.offer(new PublicPayload(UUID.randomUUID(),player,"hello"),"full"));
        }
        AtomicInteger calls=new AtomicInteger();
        try(var sender=new DiscordRestSender(i -> {calls.incrementAndGet();return new DiscordRestSender.Reply(200,0);},log,false)) {
            sender.deliver(new DiscordRestSender.Item(id,a.nonce(),"expired",System.nanoTime()-DiscordRestSender.TTL-1));check(calls.get()==0);
        }
        try(var sender=new DiscordRestSender(i -> {calls.incrementAndGet();return new DiscordRestSender.Reply(429,31000);},log,false)) {
            sender.deliver(new DiscordRestSender.Item(id,a.nonce(),"rate",System.nanoTime()));check(calls.get()==1);
        }
        try(var sender=new DiscordRestSender(i -> new DiscordRestSender.Reply(403,0),log,false)) {
            sender.deliver(new DiscordRestSender.Item(id,a.nonce(),"deny",System.nanoTime()));check(!sender.offer(a,"disabled"));
        }
        AtomicInteger retry=new AtomicInteger();
        try(var sender=new DiscordRestSender(i -> new DiscordRestSender.Reply(retry.incrementAndGet()==1?429:200,100),log,false)) {
            sender.deliver(new DiscordRestSender.Item(id,a.nonce(),"retry",System.nanoTime()));check(retry.get()==2);
        }
        globalBackoffFixtures(log, player);
        discordFixtures(log, config);
        webhookFixtures(log, config);
        System.out.println("Discord public self-test PASS checks="+checks+"; external requests=0");
    }
}
