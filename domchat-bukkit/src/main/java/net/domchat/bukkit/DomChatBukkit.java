package net.domchat.bukkit;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;


/**
 * hub / main / sigen に入れる側。発言を proxy へ渡すだけで、受け取りはしない
 * （他サーバーの発言は proxy が各プレイヤーへ直接送る）。
 *
 * <p>1.1.0 から、同じ jar が Towny の有無で振る舞いを変える。
 * <ul>
 *   <li>Towny + TownyChat がある（main）: 町/国チャンネルの発言と所属表を proxy へ送る</li>
 *   <li>Towny が無い（hub / sigen）: /tc /nc を自前で登録して proxy へ送信要求を出す</li>
 * </ul>
 */
public final class DomChatBukkit extends JavaPlugin {

    /** proxy 側の domchat と合わせること。 */
    public static final String CHANNEL = "domchat:chat";

    /** 所属表と町/国チャンネル。1.1.0 で追加した。 */
    public static final String TOWNY_CHANNEL = "domchat:towny";

    private boolean relaying;
    private boolean debug;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        relaying = getConfig().getBoolean("enabled", true);
        debug = getConfig().getBoolean("debug", false);
        if (!relaying) {
            getLogger().info("enabled: false のため中継しません（チャットはこのサーバー内で完結します）");
            return;
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, TOWNY_CHANNEL);

        boolean towny = useTownyBridge();
        FocusState focus = towny ? null : new FocusState();

        getServer().getPluginManager().registerEvents(new ChatForwarder(this, focus), this);
        if (getConfig().getBoolean("discord-public.enabled", false)) {
            getServer().getMessenger().registerOutgoingPluginChannel(this, PublicDiscordForwarder.CHANNEL);
            if (towny && hasPlugin("TownyChat")) {
                getServer().getPluginManager().registerEvents(new PublicTownyClassifier(), this);
                PublicTownyClassifier.ensureGeneralHooked();
                getServer().getScheduler().runTaskTimer(this, PublicTownyClassifier::ensureGeneralHooked, 20L, 20L);
            }
            // Unexpected Towny/TownyChat combinations cannot classify a public event.
            if (towny && hasPlugin("TownyChat") || !towny && !hasPlugin("TownyChat")) {
                getServer().getPluginManager().registerEvents(new PublicDiscordForwarder(this, focus, towny), this);
            } else {
                getLogger().warning("Public Discord relay disabled: chat scope classifier unavailable");
            }
            // 死亡文はチャットの範囲判定と関係ないので、分類器の有無に関わらず送る（1.4.0）
            if (getConfig().getBoolean("discord-public.deaths", true)) {
                getServer().getPluginManager().registerEvents(new DeathForwarder(this), this);
            }
        }
        getServer().getPluginManager().registerEvents(new PresenceSilencer(), this);

        if (towny) {
            setUpTownySide();
        } else {
            new ChannelCommands(this, focus).register(
                    getConfig().getStringList("channel-commands"));
            getLogger().info("Towny が無いので /tc /nc はこのプラグインが受け持ちます");
        }
        getLogger().info("発言を proxy(domchat) へ中継します");
    }

    /** Towny 側の組み立て。Towny が居ないサーバーからは**呼ばない**（クラスを読めない）。 */
    private void setUpTownySide() {
        TownyLink towny = new TownyLink();
        MembershipPusher pusher = new MembershipPusher(this, towny);
        getServer().getPluginManager().registerEvents(new TownyRefreshListener(pusher), this);
        pusher.start(getConfig().getLong("snapshot-interval-minutes", 10L));

        if (hasPlugin("TownyChat")) {
            TownyChannelBridge bridge = new TownyChannelBridge(this, towny);
            getServer().getPluginManager().registerEvents(bridge, this);
            bridge.ensureHooked();
            // /townychat reload で hooked が落ちると町チャットが全体へ漏れる。定期的に立て直す
            getServer().getScheduler().runTaskTimer(this, bridge::ensureHooked, 20L * 60L, 20L * 60L);
            getLogger().info("TownyChat の町/国チャンネルを他サーバーへも配ります");
        } else {
            getLogger().warning("Towny はありますが TownyChat がありません。"
                    + "/tc /nc は使えず、所属表（国名の表示）だけを送ります");
        }
    }

    private boolean useTownyBridge() {
        String mode = getConfig().getString("towny-bridge", "auto");
        if ("false".equalsIgnoreCase(mode)) {
            return false;
        }
        boolean present = hasPlugin("Towny");
        if ("true".equalsIgnoreCase(mode) && !present) {
            getLogger().warning("towny-bridge: true ですが Towny が居ないので無効にします");
        }
        return present;
    }

    /** proxy へ domchat:towny の電文を送る。送る足（オンラインのプレイヤー）が要る。 */
    void sendTowny(Player carrier, byte[] payload) {
        carrier.sendPluginMessage(this, TOWNY_CHANNEL, payload);
    }

    /** 追跡用。config の debug: true のときだけ出す。 */
    void debug(String message) {
        if (debug) {
            getLogger().info("[debug] " + message);
        }
    }

    static boolean hasPlugin(String name) {
        var plugin = org.bukkit.Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    @Override
    public void onDisable() {
        if (relaying) {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, PublicDiscordForwarder.CHANNEL);
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, TOWNY_CHANNEL);
        }
    }
}
