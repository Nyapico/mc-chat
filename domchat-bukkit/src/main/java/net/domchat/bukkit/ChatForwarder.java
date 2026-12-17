package net.domchat.bukkit;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * 発言をプレイヤーへローカル配信するのをやめ、代わりに proxy へ渡す。
 *
 * <p>イベントをキャンセルしないのが要点。キャンセルすると main の DiscordSRV が
 * 転送をやめてしまう。viewers からプレイヤーだけを外せば、コンソールのログも
 * DiscordSRV の転送も今まで通り動く。
 *
 * <p>1.1.0 から2つの分岐がある。
 * <ul>
 *   <li>main: TownyChat の町/国チャンネルの発言（{@link ChannelMark} で印が付く）は
 *       **触らずに返す**。viewers は TownyChat が決めた宛先そのものなので、
 *       外すと main の人に届かなくなるし、中継すると全サーバーへ漏れる</li>
 *   <li>hub / sigen: /tc /nc でチャンネルを向いている人の発言は、全体ではなく proxy の
 *       チャンネル配信へ回す</li>
 * </ul>
 */
public final class ChatForwarder implements Listener {

    private final DomChatBukkit plugin;
    /** Towny が無いサーバーだけ持つ。main では null。 */
    private final FocusState focus;

    ChatForwarder(DomChatBukkit plugin, FocusState focus) {
        this.plugin = plugin;
        this.focus = focus;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        // TownyChat が処理済みの町/国チャンネル。ここで中継すると全サーバーへ漏れる
        boolean marked = ChannelMark.consume(event.getPlayer().getUniqueId());
        plugin.debug("chat: marked=" + marked + " thread=" + Thread.currentThread().getName()
                + " viewers=" + event.viewers().size());
        if (marked) {
            return;
        }
        String message = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (message.isEmpty()) {
            return;
        }

        Scope focused = focus == null ? null : focus.get(event.getPlayer());
        byte[] payload;
        try {
            payload = focused == null ? chatPayload(message) : TownyWire.request(focused, message);
        } catch (IOException e) {
            // 組み立てに失敗したら中継しない。ローカル配信を残して「誰にも見えない」状態を避ける
            plugin.getLogger().warning("発言を組み立てられませんでした: " + e.getMessage());
            return;
        }

        try {
            event.viewers().removeIf(viewer -> viewer instanceof Player);
        } catch (UnsupportedOperationException e) {
            // viewers を変更できないなら、proxy へ送ると二重表示になるので送らない
            plugin.getLogger().warning("viewers を変更できないため中継しません: " + e.getMessage());
            return;
        }

        if (focused == null) {
            event.getPlayer().sendPluginMessage(plugin, DomChatBukkit.CHANNEL, payload);
        } else {
            plugin.sendTowny(event.getPlayer(), payload);
        }
    }

    private static byte[] chatPayload(String message) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF(message);
        }
        return buffer.toByteArray();
    }
}
