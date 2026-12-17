package net.domchat.proxy;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;
import java.util.Locale;

/**
 * /joinmsg — 入退出の表示を自分だけ切る。
 *
 * <p>引数なしで切り替え、`on` / `off` で明示。既定は表示する側。
 * チャット本体には影響しない（消えるのは「参加しました」「退出しました」の行だけ）。
 */
final class JoinMessageCommand implements SimpleCommand {

    private final PresenceMute mute;

    JoinMessageCommand(PresenceMute mute) {
        this.mute = mute;
    }

    @Override
    public void execute(Invocation invocation) {
        if (!(invocation.source() instanceof Player player)) {
            invocation.source().sendMessage(Component.text("プレイヤーだけが使えます"));
            return;
        }
        String[] args = invocation.arguments();
        boolean shown;
        if (args.length == 0) {
            shown = mute.toggle(player.getUniqueId());
        } else {
            String arg = args[0].toLowerCase(Locale.ROOT);
            if (arg.equals("on") || arg.equals("off")) {
                shown = arg.equals("on");
                mute.set(player.getUniqueId(), shown);
            } else {
                player.sendMessage(Component.text("使い方: /joinmsg [on|off]（引数なしで切り替え）",
                        NamedTextColor.RED));
                return;
            }
        }
        player.sendMessage(shown
                ? Component.text("入退出の表示を出します", NamedTextColor.GREEN)
                : Component.text("入退出の表示を出しません（チャットはこれまで通りです）",
                        NamedTextColor.GRAY));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return invocation.arguments().length <= 1 ? List.of("on", "off") : List.of();
    }
}
