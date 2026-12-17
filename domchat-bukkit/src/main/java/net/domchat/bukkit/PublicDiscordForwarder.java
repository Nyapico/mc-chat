package net.domchat.bukkit;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.*;
import java.io.*;
import java.util.UUID;

/** Separate fail-closed path; never derives public scope from domchat:chat. */
final class PublicDiscordForwarder implements Listener {
    static final String CHANNEL = "domchat:discordpublic";
    private final DomChatBukkit plugin;
    private final FocusState focus;
    private final boolean towny;
    PublicDiscordForwarder(DomChatBukkit plugin, FocusState focus, boolean towny) {
        this.plugin = plugin; this.focus = focus; this.towny = towny;
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        boolean allowed = towny ? PublicTownyClassifier.consume(event.getPlayer().getUniqueId())
                : focus != null && focus.get(event.getPlayer()) == null;
        if (event.isCancelled() || !allowed) return;
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (text.isBlank() || text.length() > 4096 || text.stripLeading().startsWith("/")) return;
        try {
            UUID id = UUID.randomUUID(), player = event.getPlayer().getUniqueId();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeByte(1); out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
                out.writeLong(player.getMostSignificantBits()); out.writeLong(player.getLeastSignificantBits()); out.writeUTF(text);
            }
            byte[] payload = bytes.toByteArray();
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!event.isCancelled() && event.getPlayer().isOnline())
                    event.getPlayer().sendPluginMessage(plugin, CHANNEL, payload);
            });
        } catch (IOException ignored) { plugin.getLogger().warning("Public Discord payload rejected"); }
    }
}
