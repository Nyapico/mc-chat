package net.domchat.proxy;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import java.nio.file.*;
import java.io.*;
import java.util.*;

final class DiscordPublicRelay implements AutoCloseable {
    private final ProxyConfig config;
    private final DiscordRestSender sender;
    private final VanishLookup vanish;
    DiscordPublicRelay(ProxyConfig config, DiscordRestSender sender) { this(config, sender, null); }
    DiscordPublicRelay(ProxyConfig config, DiscordRestSender sender, VanishLookup vanish) {
        this.config = config; this.sender = sender; this.vanish = vanish;
    }

    static String token(Path dir) throws IOException {
        Path file = dir.resolve("discord.token");
        String token;
        if (Files.notExists(file)) {
            token = System.getenv("DOMCHAT_DISCORD_BOT_TOKEN");
        } else {
            List<String> lines = Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8);
            if (lines.size() != 1) throw new IOException("secret unavailable");
            token = lines.getFirst();
        }
        if (token == null || token.isBlank() || token.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)))
            throw new IOException("secret unavailable");
        return token;
    }

    void presence(String server, UUID uuid, String player, boolean joined) {
        if (sender == null || !config.discord().presence() || !config.discordServer(server)) return;
        // 送れない名前でも、参加・退出のイベント処理そのものは止めない
        try { sender.offerPresence(uuid, player, PublicPayload.presence(config, server, player, joined), joined); }
        catch (IllegalArgumentException ignored) { }
    }
    @Subscribe public void onPluginMessage(PluginMessageEvent event) {
        if (!DomChatProxy.DISCORD_PUBLIC_CHANNEL.equals(event.getIdentifier())) return;
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (sender == null || !(event.getSource() instanceof ServerConnection source)) return;
        String name = source.getServerInfo().getName().toLowerCase(Locale.ROOT);
        if (!config.discordServer(name)) return;
        if (source.getPlayer().getCurrentServer().filter(s -> s == source).isEmpty()) return;
        byte[] data = event.getData();
        if (data.length > 0 && data[0] == 2) { death(name, source, data); return; }
        try {
            PublicPayload payload = PublicPayload.read(data);
            if (!payload.player().equals(source.getPlayer().getUniqueId())) return;
            sender.offer(payload, PublicPayload.display(config, name, source.getPlayer().getUsername(), payload.message()),
                    // webhook の投稿者名に台名を付けて、どこでの発言か分かるようにする（1.4.0）
                    PublicPayload.webhookContent(payload.message()), "[" + name + "] " + source.getPlayer().getUsername());
        } catch (IOException | IllegalArgumentException ignored) { /* malformed/untrusted input is never forwarded */ }
    }
    /** 版番号 2 = 死亡文（1.4.0）。バックエンドで日本語にしてある本文をそのまま埋め込みにする。 */
    private void death(String server, ServerConnection source, byte[] data) {
        if (data.length < 36 || data.length > 3100) return;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            in.readUnsignedByte();
            UUID id = new UUID(in.readLong(), in.readLong()), player = new UUID(in.readLong(), in.readLong());
            String text = in.readUTF();
            if (in.available() != 0 || !player.equals(source.getPlayer().getUniqueId())) return;
            if (vanish != null && vanish.isVanished(player)) return;
            StringBuilder clean = new StringBuilder();
            text.codePoints().forEach(c -> clean.appendCodePoint(Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029 ? ' ' : c));
            String body = clean.toString().strip();
            if (body.isEmpty()) return;
            sender.offerDeath(id, player, source.getPlayer().getUsername(), "[" + server + "] " + body);
        } catch (IOException | IllegalArgumentException ignored) { /* malformed/untrusted input is never forwarded */ }
    }
    @Override public void close() { if (sender != null) sender.close(); }
}
