package net.domchat.bukkit;

import com.palmergames.bukkit.TownyChat.Chat;
import com.palmergames.bukkit.TownyChat.channels.Channel;
import com.palmergames.bukkit.TownyChat.channels.channelTypes;
import com.palmergames.bukkit.TownyChat.events.AsyncChatHookEvent;
import org.bukkit.event.*;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import java.util.UUID;

/** The exact legacy event must have passed the actual unlimited general hook. */
@SuppressWarnings("deprecation")
final class PublicTownyClassifier implements Listener {
    private record Mark(AsyncPlayerChatEvent event, long at) {}
    private static final ThreadLocal<Mark> CURRENT = new ThreadLocal<>();
    @EventHandler(priority = EventPriority.LOWEST)
    public void begin(AsyncPlayerChatEvent event) { CURRENT.remove(); }
    @EventHandler(priority = EventPriority.MONITOR)
    public void hook(AsyncChatHookEvent event) {
        Channel c = event.getChannel();
        if (!event.isCancelled() && isPublic(c))
            CURRENT.set(new Mark(event.getAsyncPlayerChatEvent(), System.nanoTime()));
        else CURRENT.remove();
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void finish(AsyncPlayerChatEvent event) {
        Mark m = CURRENT.get();
        if (m == null || m.event() != event || event.isCancelled()) CURRENT.remove();
    }
    static boolean isPublic(Channel c) {
        return c != null && "general".equals(c.getName()) && c.getType() == channelTypes.GLOBAL && c.getRange() == -1.0;
    }
    static boolean consume(UUID player) {
        Mark m = CURRENT.get(); CURRENT.remove();
        return m != null && !m.event().isCancelled() && m.event().getPlayer().getUniqueId().equals(player)
                && System.nanoTime() - m.at() < 200_000_000L;
    }
    static void ensureGeneralHooked() {
        try {
            Chat chat = Chat.getTownyChat();
            if (chat == null || chat.getChannelsHandler() == null) return;
            for (Channel c : chat.getChannelsHandler().getAllChannels().values()) if (isPublic(c)) c.setHooked(true);
        } catch (RuntimeException | LinkageError ignored) { /* no classification means no outgoing message */ }
    }
}
