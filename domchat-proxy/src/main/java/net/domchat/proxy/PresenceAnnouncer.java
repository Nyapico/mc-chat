package net.domchat.proxy;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ネットワークへの参加・退出だけを流す。サーバー間の移動では何も出さない。
 *
 * <p>queue を経由して入る動線があるので、「最初の接続」ではなく
 * 「除外サーバー以外へ最初に着いたとき」を参加とみなす。
 */
public final class PresenceAnnouncer {

    private final ProxyConfig config;
    private final Formats formats;
    private final Broadcaster broadcaster;
    private final PresenceMute mute;
    private final VanishLookup vanish;
    private final DiscordPublicRelay discord;

    /** 参加を流したプレイヤーと、その最後の居場所。退出時のタグに使う。 */
    private final Map<UUID, String> lastServer = new ConcurrentHashMap<>();

    PresenceAnnouncer(ProxyConfig config, Formats formats, Broadcaster broadcaster, PresenceMute mute,
                      VanishLookup vanish, DiscordPublicRelay discord) {
        this.config = config;
        this.formats = formats;
        this.broadcaster = broadcaster;
        this.mute = mute;
        this.vanish = vanish;
        this.discord = discord;
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        String serverName = player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName())
                .orElse(null);
        if (serverName == null || config.isIgnored(serverName)) {
            return;
        }
        // 値が入れ替わっただけならサーバー移動。参加を流すのは最初の1回だけ
        if (lastServer.put(player.getUniqueId(), serverName) != null) {
            return;
        }
        // vanish 中の人は参加を流さない。退出時に辻褄が合うよう、居場所は上で記録してある
        if (vanish.isVanished(player.getUniqueId())) {
            return;
        }
        // /joinmsg off にしている人には届けない
        broadcaster.sendIf(formats.join(config.tag(serverName), player.getUsername()),
                viewer -> !mute.isMuted(viewer.getUniqueId()));
        if (discord != null) discord.presence(serverName, player.getUniqueId(), player.getUsername(), true);
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        Player player = event.getPlayer();
        // 切断時点で getCurrentServer() は空になり得るので、記録しておいた居場所を使う
        String serverName = lastServer.remove(player.getUniqueId());
        if (serverName == null) {
            return;  // 参加を流していない（ログイン途中 / 除外サーバーにしか居なかった）
        }
        if (vanish.isVanished(player.getUniqueId())) {
            return;
        }
        broadcaster.sendIf(formats.quit(config.tag(serverName), player.getUsername()),
                viewer -> !mute.isMuted(viewer.getUniqueId()));
        if (discord != null) discord.presence(serverName, player.getUniqueId(), player.getUsername(), false);
    }
}
