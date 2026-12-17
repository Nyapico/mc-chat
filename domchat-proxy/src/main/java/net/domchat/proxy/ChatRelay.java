package net.domchat.proxy;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;

/** バックエンドから届いた発言を全サーバーへ配る。 */
public final class ChatRelay {

    private final ProxyConfig config;
    private final Formats formats;
    private final Broadcaster broadcaster;
    private final MembershipRegistry registry;
    private final Logger logger;

    ChatRelay(ProxyConfig config, Formats formats, Broadcaster broadcaster,
              MembershipRegistry registry, Logger logger) {
        this.config = config;
        this.formats = formats;
        this.broadcaster = broadcaster;
        this.registry = registry;
        this.logger = logger;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!DomChatProxy.CHANNEL.equals(event.getIdentifier())) {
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

        String message;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            message = in.readUTF();
        } catch (IOException e) {
            logger.warn("{} から届いた発言を読めませんでした: {}", serverName, e.toString());
            return;
        }
        if (message.isEmpty()) {
            return;
        }

        String player = source.getPlayer().getUsername();
        broadcaster.send(formats.chat(config.tag(serverName), player, message,
                registry.of(player).orElse(Membership.NONE)));
    }
}
