package net.domchat.bukkit;

import com.palmergames.bukkit.TownyChat.Chat;
import com.palmergames.bukkit.TownyChat.channels.Channel;
import com.palmergames.bukkit.TownyChat.events.AsyncChatHookEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * TownyChat の町/国/同盟チャンネルの発言を proxy へ渡す（main 専用）。
 *
 * <p>main の中の配信は TownyChat に任せたままにする。こちらが配るのは
 * **他サーバーに居る同じ町・国の人**の分だけなので、range・ミュート・チャンネル離脱といった
 * TownyChat の判定は main 側でこれまで通り効く。
 *
 * <p>あわせて {@link ChannelMark} に印を付ける。付けないと、このあと必ず発火する
 * 新 AsyncChatEvent を {@link ChatForwarder} が拾って全体チャットへ流してしまう。
 *
 * <p>⚠ TownyChat は **チャンネルに hooked が立っていないと AsyncChatHookEvent を出さない**
 * （{@code StandardChannel#chatProcess} の {@code isHooked()} 分岐）。
 * Channels.yml に書き忘れると印が付かず、町チャットが全サーバーへ漏れる。
 * 設定に頼らず {@link #ensureHooked()} で毎回立て直す。
 */
final class TownyChannelBridge implements Listener {

    private final DomChatBukkit plugin;
    private final TownyLink towny;

    TownyChannelBridge(DomChatBukkit plugin, TownyLink towny) {
        this.plugin = plugin;
        this.towny = towny;
    }

    /**
     * 町/国/同盟チャンネルに hooked を立てる。
     *
     * <p>起動時と、定期的に呼ぶ。{@code /townychat reload} で Channels.yml から読み直されると
     * 設定に hooked が無い場合に落ちてしまうため、こちらで立て直す。
     */
    void ensureHooked() {
        Chat townyChat = Chat.getTownyChat();
        if (townyChat == null || townyChat.getChannelsHandler() == null) {
            return;
        }
        List<String> hooked = new ArrayList<>();
        for (Channel channel : townyChat.getChannelsHandler().getAllChannels().values()) {
            if (scopeOf(channel) == null || channel.isHooked()) {
                continue;
            }
            channel.setHooked(true);
            hooked.add(channel.getName());
        }
        if (!hooked.isEmpty()) {
            plugin.getLogger().info("TownyChat のチャンネルに hooked を立てました: " + String.join(", ", hooked));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTownyChannel(AsyncChatHookEvent event) {
        plugin.debug("hook: channel=" + (event.getChannel() == null ? "null" : event.getChannel().getName())
                + " type=" + (event.getChannel() == null ? "null" : event.getChannel().getType())
                + " thread=" + Thread.currentThread().getName());
        Scope scope = scopeOf(event);
        if (scope == null) {
            return; // 全体チャットは ChatForwarder の担当
        }
        Player player = event.getPlayer();
        String message = event.getMessage();
        if (player == null || message == null || message.isEmpty()) {
            return;
        }

        // 全体へ流さないための印。proxy へ送れなくても付ける（漏らすよりは届かないほうがまし）
        ChannelMark.set(player.getUniqueId());
        plugin.debug("hook: 印を付けた scope=" + scope + " player=" + player.getName());

        String scopeKey = scope == Scope.TOWN ? towny.townOf(player) : towny.nationOf(player);
        if (scopeKey == null) {
            return;
        }
        try {
            plugin.sendTowny(player, TownyWire.channel(scope, scopeKey, message, true));
        } catch (IOException e) {
            plugin.getLogger().warning("チャンネル発言を組み立てられませんでした: " + e.getMessage());
        }
    }

    private static Scope scopeOf(AsyncChatHookEvent event) {
        return scopeOf(event.getChannel());
    }

    private static Scope scopeOf(Channel channel) {
        if (channel == null || channel.getType() == null) {
            return null;
        }
        return switch (channel.getType()) {
            case TOWN -> Scope.TOWN;
            case NATION -> Scope.NATION;
            case ALLIANCE -> Scope.ALLIANCE;
            default -> null;
        };
    }
}
