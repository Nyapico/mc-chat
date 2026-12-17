package net.domchat.proxy;

import com.google.gson.*;
import org.slf4j.Logger;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.function.BooleanSupplier;

/** Worker-owned, memory-only credentials. HTTP failures never expose request URIs or bodies. */
final class DiscordWebhook implements DiscordRestSender.Transport {
    record Response(int status, String body) {
        @Override public String toString() { return "Discord HTTP " + status; }
    }
    interface Http { Response exchange(HttpRequest request) throws Exception; }
    private final String botToken, channelId;
    private final DiscordRestSender.Transport bot;
    private final DiscordAvatar avatar;
    private final Logger logger;
    private final Http http;
    private String id, token;
    private boolean disabled;

    DiscordWebhook(String botToken, String channelId, DiscordRestSender.Transport bot,
                   DiscordAvatar avatar, Logger logger, Http http) {
        this.botToken = botToken; this.channelId = channelId; this.bot = bot;
        this.avatar = avatar; this.logger = logger; this.http = http;
    }

    static Http http() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return request -> {
            try {
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                return new Response(response.statusCode(), response.body());
            } catch (InterruptedException e) {
                throw new InterruptedException("Discord HTTP interrupted");
            } catch (Exception ignored) {
                throw new IOException("Discord HTTP unavailable");
            }
        };
    }

    public DiscordRestSender.Reply send(DiscordRestSender.Item item) throws Exception {
        return send(item, () -> true);
    }

    public DiscordRestSender.Reply send(DiscordRestSender.Item item, BooleanSupplier active) throws Exception {
        try {
            return deliver(item, active);
        } catch (InterruptedException ignored) {
            throw new InterruptedException("Discord webhook interrupted");
        } catch (Exception ignored) {
            throw new IOException("Discord webhook unavailable");
        }
    }

    private DiscordRestSender.Reply deliver(DiscordRestSender.Item item, BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) return new DiscordRestSender.Reply(204, 0);
        if (item.presence() != null) return bot.send(item, active);
        if (!disabled && id == null) {
            Response response = manage("GET");
            if (denied(response)) disable(response.status());
            else if (response.status() < 200 || response.status() >= 300) return DiscordRestSender.reply(response);
            else {
                JsonArray hooks = JsonParser.parseString(response.body()).getAsJsonArray();
                for (JsonElement element : hooks) {
                    if (!element.isJsonObject()) continue;
                    JsonObject hook = element.getAsJsonObject();
                    if (hook.has("name") && "domchat".equals(hook.get("name").getAsString())
                            && hook.has("type") && hook.get("type").getAsInt() == 1 && remember(hook)) break;
                }
                if (id == null && active.getAsBoolean()) {
                    response = manage("POST");
                    if (denied(response)) disable(response.status());
                    else if (response.status() < 200 || response.status() >= 300) return DiscordRestSender.reply(response);
                    else if (!remember(JsonParser.parseString(response.body()).getAsJsonObject()))
                        throw new IOException("Discord webhook credentials unavailable");
                }
            }
        }
        if (!active.getAsBoolean()) return new DiscordRestSender.Reply(204, 0);
        if (disabled) return bot.send(item, active);
        String face = avatar.url(item.player());
        // Management and skin lookup consume the same item TTL as the final send.
        if (!active.getAsBoolean()) return new DiscordRestSender.Reply(204, 0);
        String body = "{\"content\":" + PublicPayload.json(item.webhookContent())
                + ",\"username\":" + PublicPayload.json(username(item.username()))
                + ",\"avatar_url\":" + PublicPayload.json(face) + ",\"allowed_mentions\":{\"parse\":[]}}";
        HttpRequest request = request("https://discord.com/api/v10/webhooks/" + id + "/" + token + "?wait=false")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        Response response = http.exchange(request);
        if (response.status() == 404 || response.status() == 401) {
            id = null; token = null;
            return new DiscordRestSender.Reply(response.status(), -1, true);
        }
        return DiscordRestSender.reply(response);
    }

    private Response manage(String method) throws Exception {
        HttpRequest.Builder builder = request("https://discord.com/api/v10/channels/" + channelId + "/webhooks")
                .header("Authorization", "Bot " + botToken);
        if (method.equals("POST")) builder.POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"domchat\"}"));
        else builder.GET();
        return http.exchange(builder.build());
    }
    private static HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json").header("User-Agent", "DomChat/1.3.1");
    }
    private boolean remember(JsonObject hook) {
        if (!hook.has("id") || !hook.has("token") || hook.get("token").isJsonNull()) return false;
        String nextId = hook.get("id").getAsString(), nextToken = hook.get("token").getAsString();
        if (!nextId.matches("[0-9]{1,20}") || !nextToken.matches("[A-Za-z0-9_.-]+")) return false;
        id = nextId; token = nextToken;
        return true;
    }
    private static boolean denied(Response response) { return response.status() == 401 || response.status() == 403; }
    private void disable(int status) {
        disabled = true; id = null; token = null;
        logger.warn("Discord webhook unavailable; using Bot messages: HTTP {}", status);
    }
    static String username(String name) {
        String clean = name.replaceAll("(?i)discord", "dísc0rd");
        if (clean.isBlank()) clean = "Steve";
        if (clean.codePointCount(0, clean.length()) > 80) clean = clean.substring(0, clean.offsetByCodePoints(0, 80));
        return clean;
    }
}
