package net.domchat.bukkit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Towny が入っていないサーバー（hub / sigen）で /tc /nc を使えるようにする。
 *
 * <p>本文を付ければその1回だけ、付けなければ以後の発言をそのチャンネルへ流す（もう一度打つと解除）。
 * 宛先（どの町・どの国か）は proxy が所属表から決めるので、main が動いていなくても打てる。
 *
 * <p>main では TownyChat が同じコマンドを持っているので、こちらは登録しない。
 */
final class ChannelCommands {

    private final DomChatBukkit plugin;
    private final FocusState focus;

    ChannelCommands(DomChatBukkit plugin, FocusState focus) {
        this.plugin = plugin;
        this.focus = focus;
    }

    /** config の channel-commands を順に登録する。既に誰かが使っている名前は飛ばす。 */
    void register(List<String> names) {
        CommandMap map = plugin.getServer().getCommandMap();
        for (String raw : names) {
            String name = raw.trim().toLowerCase(Locale.ROOT);
            Scope scope = scopeOf(name);
            if (name.isEmpty()) {
                continue;
            }
            if (map.getCommand(name) != null) {
                plugin.getLogger().warning("/" + name + " は別のプラグインが使っているので登録しません");
                continue;
            }
            map.register("domchat", new ChannelCommand(name, scope));
            plugin.getLogger().info("/" + name + " を登録しました");
        }
    }

    /** g（全体へ戻る）だけは scope を持たない。 */
    private static Scope scopeOf(String name) {
        return switch (name) {
            case "tc" -> Scope.TOWN;
            case "nc" -> Scope.NATION;
            case "ac" -> Scope.ALLIANCE;
            default -> null;
        };
    }

    private final class ChannelCommand extends Command {

        private final Scope scope;

        private ChannelCommand(String name, Scope scope) {
            super(name);
            this.scope = scope;
            setDescription(scope == null ? "全体チャットへ戻る" : "町/国チャットへ流す");
            setUsage("/" + name + " [本文]");
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("このコマンドはプレイヤーだけが使えます", NamedTextColor.RED));
                return true;
            }
            if (scope == null) {
                focus.clear(player);
                player.sendMessage(Component.text("全体チャットへ戻りました", NamedTextColor.GRAY));
                return true;
            }
            if (args.length == 0) {
                if (scope.equals(focus.get(player))) {
                    focus.clear(player);
                    player.sendMessage(Component.text("全体チャットへ戻りました", NamedTextColor.GRAY));
                } else {
                    focus.set(player, scope);
                    player.sendMessage(Component.text(label(scope) + "へ流します（もう一度 /"
                            + getName() + " で戻ります）", NamedTextColor.GRAY));
                }
                return true;
            }
            send(player, String.join(" ", args));
            return true;
        }

        private void send(Player player, String message) {
            try {
                plugin.sendTowny(player, TownyWire.request(scope, message));
            } catch (IOException e) {
                plugin.getLogger().warning("チャンネル発言を組み立てられませんでした: " + e.getMessage());
                player.sendMessage(Component.text("送れませんでした", NamedTextColor.RED));
            }
        }
    }

    private static String label(Scope scope) {
        return switch (scope) {
            case TOWN -> "タウンチャット";
            case NATION -> "ネーションチャット";
            case ALLIANCE -> "同盟チャット";
        };
    }
}
