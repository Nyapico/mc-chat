package net.domchat.proxy;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Locale;

/**
 * 町/国チャンネルの配信と、所属表の受け取り。
 *
 * <p>Towny が動いているのは main だけなので、
 * 「誰がどの町・国に居るか」は main から来たものを使い、配信先の判定は proxy が行う。
 * こうしておくと main に誰も居なくても hub / sigen から /tc /nc を打てる
 * （proxy からバックエンドへの plugin message はプレイヤー経由でしか送れないため、
 * main へ問い合わせる作りにはできない）。
 */
public final class ChannelRouter {

    private final ProxyConfig config;
    private final Formats formats;
    private final Broadcaster broadcaster;
    private final MembershipRegistry registry;
    private final Logger logger;

    ChannelRouter(ProxyConfig config, Formats formats, Broadcaster broadcaster,
                  MembershipRegistry registry, Logger logger) {
        this.config = config;
        this.formats = formats;
        this.broadcaster = broadcaster;
        this.registry = registry;
        this.logger = logger;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!DomChatProxy.TOWNY_CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        // 自分のチャンネルはクライアントへ流さない
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        // 送り元がサーバーでないもの（＝クライアントが直接送ってきたもの）は、なりすましなので捨てる
        if (!(event.getSource() instanceof ServerConnection source)) {
            return;
        }
        String serverName = source.getServerInfo().getName();
        if (config.isIgnored(serverName)) {
            return;
        }

        TownyPayload payload;
        try {
            payload = TownyPayload.decode(event.getData());
        } catch (IOException e) {
            logger.warn("{} から届いた domchat:towny を読めませんでした: {}", serverName, e.toString());
            return;
        }
        if (payload == null) {
            return;
        }

        Player sender = source.getPlayer();
        switch (payload) {
            case TownyPayload.Snapshot snapshot -> registry.applySnapshot(snapshot);
            case TownyPayload.Delta delta -> registry.applyDelta(delta.name(), delta.membership());
            case TownyPayload.ChannelMessage channel -> deliver(channel, sender.getUsername(), serverName);
            case TownyPayload.Request request -> handleRequest(request, sender, serverName);
        }
    }

    /** main の TownyChat が流した発言を、他サーバーに居る同じ町・国の人へ配る。 */
    private void deliver(TownyPayload.ChannelMessage channel, String senderName, String originServer) {
        var line = formats.channel(channel.scope(), senderName, channel.message(),
                registry.of(senderName).orElse(Membership.NONE));
        String origin = originServer.toLowerCase(Locale.ROOT);
        broadcaster.sendIf(line, player -> {
            if (channel.deliveredLocally() && onServer(player, origin)) {
                // 発言元のサーバーでは TownyChat が既に配っている。二重に出さない
                return false;
            }
            return registry.inScope(channel.scope(), channel.scopeKey(), player.getUsername());
        });
    }

    /** Towny の無いサーバー（hub / sigen）から届いた送信要求。宛先は proxy が所属表で決める。 */
    private void handleRequest(TownyPayload.Request request, Player sender, String originServer) {
        String scopeKey = registry.scopeKeyFor(request.scope(), sender.getUsername());
        if (scopeKey == null || scopeKey.isEmpty()) {
            sender.sendMessage(formats.plain(config.noMembershipMessage()));
            return;
        }
        deliver(new TownyPayload.ChannelMessage(request.scope(), scopeKey, request.message(), false),
                sender.getUsername(), originServer);
    }

    private static boolean onServer(Player player, String lowerServerName) {
        return player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName().toLowerCase(Locale.ROOT))
                .filter(lowerServerName::equals)
                .isPresent();
    }
}
