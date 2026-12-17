package net.domchat.proxy;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import org.slf4j.Logger;

import java.nio.file.Path;

/**
 * hub / main / sigen の発言と入退出をまとめて全プレイヤーへ配る。
 *
 * <p>proxy は全プレイヤーの接続を握っているので、他サーバーに居る人へも直接
 * メッセージを送れる。バックエンド側は送るだけで受け取りの実装を持たない。
 */
@Plugin(id = "domchat", name = "DomChat", version = "1.4.0",
        description = "hub / main / sigen のチャットと入退出を統合する",
        authors = {"Nyapico_"})
public final class DomChatProxy {

    /** バックエンド側の domchat と合わせること。 */
    public static final MinecraftChannelIdentifier CHANNEL =
            MinecraftChannelIdentifier.create("domchat", "chat");

    /** 所属表の受け取りと町/国チャンネル。1.1.0 で追加した。 */
    public static final MinecraftChannelIdentifier TOWNY_CHANNEL =
            MinecraftChannelIdentifier.create("domchat", "towny");

    public static final MinecraftChannelIdentifier DISCORD_PUBLIC_CHANNEL = MinecraftChannelIdentifier.create("domchat", "discordpublic");
    private DiscordPublicRelay discordPublic;
    private DiscordInbound discordInbound;
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    @Inject
    public DomChatProxy(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (discordInbound != null) discordInbound.close();
        if (discordPublic != null) discordPublic.close();
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        ProxyConfig config = ProxyConfig.load(dataDirectory, logger);
        Formats formats = new Formats(config);
        Broadcaster broadcaster = new Broadcaster(server, config);

        MembershipRegistry registry = MembershipRegistry.load(dataDirectory, logger);
        PresenceMute mute = PresenceMute.load(dataDirectory, logger);
        VanishLookup vanish = new VanishLookup(logger);

        server.getChannelRegistrar().register(DISCORD_PUBLIC_CHANNEL);
        DiscordRestSender sender = null;
        if (config.discord().enabled()) {
            try {
                String token = DiscordPublicRelay.token(dataDirectory);
                sender = new DiscordRestSender(token, config.discord().channelId(), config.discord().webhook(), logger);
                if (config.discord().inbound()) {
                    discordInbound = new DiscordInbound(token, config,
                            (name, message) -> broadcaster.send(formats.discord(name, message)), logger);
                }
            } catch (Exception | LinkageError ignored) {
                if (sender != null) sender.close();
                sender = null;
                logger.warn("Discord 中継を開始できません: 設定またはトークンを確認してください");
            }
        }
        logger.info("Discord 中継: {}・対象台 {}・受信 {}", sender == null ? "無効" : "有効",
                config.discord().servers(), discordInbound == null ? "off" : "on");
        discordPublic = new DiscordPublicRelay(config, sender, vanish);
        server.getEventManager().register(this, discordPublic);
        server.getChannelRegistrar().register(CHANNEL);
        server.getChannelRegistrar().register(TOWNY_CHANNEL);
        server.getEventManager().register(this, new ChatRelay(config, formats, broadcaster, registry, logger));
        server.getEventManager().register(this, new PresenceAnnouncer(config, formats, broadcaster, mute, vanish, discordPublic));

        // /joinmsg で、入退出の表示を自分だけ切れる
        server.getCommandManager().register(
                server.getCommandManager().metaBuilder("joinmsg")
                        .aliases("joinmessage", "jm")
                        .plugin(this)
                        .build(),
                new JoinMessageCommand(mute));
        server.getEventManager().register(this,
                new ChannelRouter(config, formats, broadcaster, registry, logger));

        logger.info("domchat: 統合対象 {} / 除外 {} / 所属表 {} 人",
                config.serverNames(), config.ignoredServers(), registry.size());
    }
}
