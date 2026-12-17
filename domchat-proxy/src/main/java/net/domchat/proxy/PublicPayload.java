package net.domchat.proxy;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

record PublicPayload(UUID id, UUID player, String message) {
    static PublicPayload read(byte[] bytes) throws IOException {
        if (bytes.length < 36 || bytes.length > 12323) throw new IOException("size");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != 1) throw new IOException("version");
            UUID id = new UUID(in.readLong(), in.readLong()), player = new UUID(in.readLong(), in.readLong());
            String text = in.readUTF();
            if (in.available() != 0 || text.isBlank() || text.length() > 4096 || text.stripLeading().startsWith("/"))
                throw new IOException("content");
            return new PublicPayload(id, player, text);
        }
    }
    String nonce() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }
    private static String server(ProxyConfig config, String server, String player) {
        server = server.toLowerCase(Locale.ROOT);
        if (!config.discordServer(server) || !player.matches("\\.?[A-Za-z0-9_]{1,16}"))
            throw new IllegalArgumentException("identity");
        return server;
    }
    static String display(ProxyConfig config, String server, String player, String text) {
        server = server(config, server, player);
        String prefix = "[" + escape(server) + "] " + escape(player) + ": ";
        return prefix + clipped(text, 2000 - prefix.length());
    }
    static String webhookContent(String text) { return clipped(text, 2000); }
    private static String clipped(String text, int limit) {
        StringBuilder clean = new StringBuilder(escape(text));
        if (limit < 1) throw new IllegalArgumentException("identity");
        if (clean.length() > limit) {
            int end = limit - 1;
            if (end > 0 && Character.isHighSurrogate(clean.charAt(end - 1))) end--;
            // Don't finish on an unpaired Markdown escape.
            while (end > 0 && clean.charAt(end - 1) == '\\') end--;
            clean.setLength(end); clean.append('…');
        }
        return clean.toString();
    }
    static String presence(ProxyConfig config, String server, String player, boolean joined) {
        server = server(config, server, player);
        return "[" + server + "] " + player + (joined ? " がサーバーに参加しました" : " がサーバーから退出しました");
    }
    static String escape(String text) {
        StringBuilder clean = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029) {
                clean.append(' '); return;
            }
            if (c == '@') { clean.append("@\u200b"); return; }
            if ("\\`*_~|>[]()#".indexOf(c) >= 0) clean.append('\\');
            clean.appendCodePoint(c);
        });
        return clean.toString();
    }
    static String json(String text) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '\\' -> b.append("\\\\"); case '"' -> b.append("\\\"");
                default -> { if (c < 32) b.append(String.format("\\u%04x", (int)c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }
}
