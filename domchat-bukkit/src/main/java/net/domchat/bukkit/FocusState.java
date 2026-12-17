package net.domchat.bukkit;

import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Towny の無いサーバー（hub / sigen）で「いま町チャットに向かって喋っている」状態を覚えておく。
 * main では TownyChat が同じことをしているので、こちらは使わない。
 */
final class FocusState {

    private final Map<UUID, Scope> focused = new ConcurrentHashMap<>();

    Scope get(Player player) {
        return focused.get(player.getUniqueId());
    }

    void set(Player player, Scope scope) {
        focused.put(player.getUniqueId(), scope);
    }

    void clear(Player player) {
        focused.remove(player.getUniqueId());
    }
}
