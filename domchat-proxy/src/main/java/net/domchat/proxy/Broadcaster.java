package net.domchat.proxy;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;

import java.util.function.Predicate;

/** 除外サーバーに居る人を飛ばして、全プレイヤーへ1行送る。 */
final class Broadcaster {

    private final ProxyServer server;
    private final ProxyConfig config;

    Broadcaster(ProxyServer server, ProxyConfig config) {
        this.server = server;
        this.config = config;
    }

    void send(Component line) {
        sendIf(line, player -> true);
    }

    /** 宛先を絞って送る。町/国チャンネル用。除外サーバーの扱いは全体チャットと同じ。 */
    void sendIf(Component line, Predicate<Player> filter) {
        for (Player player : server.getAllPlayers()) {
            String current = player.getCurrentServer()
                    .map(connection -> connection.getServerInfo().getName())
                    .orElse(null);
            if (current != null && config.isIgnored(current)) {
                continue;
            }
            if (!filter.test(player)) {
                continue;
            }
            player.sendMessage(line);
        }
    }
}
