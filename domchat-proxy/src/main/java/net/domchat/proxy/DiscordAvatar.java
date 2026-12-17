package net.domchat.proxy;

import com.google.gson.*;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Only the outbound worker accesses this bounded, one-hour cache (including lookup failures). */
final class DiscordAvatar {
    static final String STEVE = "https://mc-heads.net/avatar/MHF_Steve/128";
    private static final long TTL = TimeUnit.HOURS.toNanos(1);
    private record Entry(String url, long at) {}
    private final Map<UUID, Entry> cache = new LinkedHashMap<>();
    private final DiscordWebhook.Http http;
    private final LongSupplier clock;

    DiscordAvatar(DiscordWebhook.Http http) { this(http, System::nanoTime); }
    DiscordAvatar(DiscordWebhook.Http http, LongSupplier clock) { this.http = http; this.clock = clock; }

    String url(UUID player) throws InterruptedException {
        if (player.getMostSignificantBits() != 0) return face(player.toString().replace("-", ""));
        long now = clock.getAsLong();
        cache.entrySet().removeIf(entry -> now - entry.getValue().at() >= TTL);
        Entry found = cache.get(player);
        if (found != null) return found.url();
        String result = STEVE;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.geysermc.org/v2/skin/"
                            + Long.toUnsignedString(player.getLeastSignificantBits())))
                    .timeout(Duration.ofSeconds(2)).header("User-Agent", "DomChat/1.3.1").GET().build();
            DiscordWebhook.Response response = http.exchange(request);
            if (response.status() >= 200 && response.status() < 300) {
                JsonObject skin = JsonParser.parseString(response.body()).getAsJsonObject();
                JsonElement texture = skin.get("texture_id");
                if (texture != null && texture.isJsonPrimitive() && texture.getAsString().matches("[A-Za-z0-9_-]{1,256}"))
                    result = face(texture.getAsString());
            }
        } catch (InterruptedException ignored) { throw new InterruptedException("Discord avatar interrupted"); }
        catch (Exception ignored) { /* Failed lookups use Steve for one hour, without logging remote data. */ }
        if (cache.size() >= 20000) cache.remove(cache.keySet().iterator().next());
        cache.put(player, new Entry(result, clock.getAsLong()));
        return result;
    }
    private static String face(String key) { return "https://mc-heads.net/avatar/" + key + "/128"; }
}
