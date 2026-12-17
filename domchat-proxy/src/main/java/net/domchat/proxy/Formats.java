package net.domchat.proxy;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/** config の書式文字列を1行の Component にする。 */
final class Formats {

    private static final String MESSAGE = "%message%";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final ProxyConfig config;

    Formats(ProxyConfig config) {
        this.config = config;
    }

    Component chat(String tag, String player, String message, Membership membership) {
        return render(config.chatFormat(), tag, player, message, membership);
    }

    Component discord(String name, String message) {
        // Parse only the configured template as legacy text. Both untrusted values stay literal,
        // including repeated placeholders and placeholder-looking text inside names/messages.
        String format = config.discord().inboundFormat();
        Component line = Component.empty();
        int from = 0;
        while (from < format.length()) {
            int playerAt = format.indexOf("%player%", from);
            int messageAt = format.indexOf(MESSAGE, from);
            int at = playerAt < 0 ? messageAt : messageAt < 0 ? playerAt : Math.min(playerAt, messageAt);
            if (at < 0) return line.append(LEGACY.deserialize(format.substring(from)));
            line = line.append(LEGACY.deserialize(format.substring(from, at)));
            boolean player = at == playerAt;
            line = line.append(Component.text(player ? name : message));
            from = at + (player ? "%player%".length() : MESSAGE.length());
        }
        return line;
    }

    /** 町/国/同盟チャンネルの1行。サーバー名は出さない（どこから喋っても同じ見え方にする）。 */
    Component channel(Scope scope, String player, String message, Membership membership) {
        return render(config.channelFormat(scope), "", player, message, membership);
    }

    Component join(String tag, String player) {
        return render(config.joinFormat(), tag, player, null, null);
    }

    Component quit(String tag, String player) {
        return render(config.quitFormat(), tag, player, null, null);
    }

    Component plain(String text) {
        return LEGACY.deserialize(text);
    }

    private Component render(String format, String tag, String player, String message, Membership membership) {
        // %message% の位置は差し込み前に決める。名前やタグの中身が書式として解釈されないように
        int at = format.indexOf(MESSAGE);
        if (at < 0) {
            return LEGACY.deserialize(fill(format, tag, player, membership));
        }
        String body = message == null ? "" : message;
        // 本文だけは legacy に通さない。発言者が &c と打っても色にならないようにする
        return Component.empty()
                .append(LEGACY.deserialize(fill(format.substring(0, at), tag, player, membership)))
                .append(Component.text(body))
                .append(LEGACY.deserialize(fill(format.substring(at + MESSAGE.length()), tag, player, membership)));
    }

    private String fill(String format, String tag, String player, Membership membership) {
        String town = membership == null ? "" : nullToBlank(membership.town());
        String nation = membership == null ? "" : nullToBlank(membership.nation());
        String nationTag = membership == null ? "" : nullToBlank(membership.nationLabel());
        // 所属が無いときは節ごと消す。書式に %nationprefix% を置いておけば空になるだけで崩れない
        String prefix = nation.isEmpty() ? ""
                : config.nationPrefixFormat().replace("%nation%", nation).replace("%nationtag%", nationTag);
        return format
                .replace("%nationprefix%", prefix)
                .replace("%nationtag%", nationTag)
                .replace("%nation%", nation)
                .replace("%town%", town)
                .replace("%server%", tag)
                .replace("%player%", player);
    }

    private static String nullToBlank(String value) {
        return value == null ? "" : value;
    }
}
