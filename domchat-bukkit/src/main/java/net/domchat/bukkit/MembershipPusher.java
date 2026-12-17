package net.domchat.bukkit;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「誰がどの町・国に居るか」を proxy へ送る（main 専用）。
 *
 * <p>proxy は受け取った表だけで配信先を決める。こうしておくと main に誰も居なくても
 * hub / sigen から /tc /nc を打てる。
 *
 * <p>プラグインメッセージは1通あたりの上限があるので、分割して送る。
 * proxy 側は first で作り直し、last が来たところで一気に差し替える。
 */
final class MembershipPusher {

    /** 1通あたりの人数。1人 40〜80 バイト程度なので、上限（32KiB）に対して十分小さい。 */
    private static final int CHUNK = 120;

    private final DomChatBukkit plugin;
    private final TownyLink towny;

    private boolean pushQueued;

    MembershipPusher(DomChatBukkit plugin, TownyLink towny) {
        this.plugin = plugin;
        this.towny = towny;
    }

    /** 起動直後と、そのあと一定間隔で全体を送る。取りこぼしの保険。 */
    void start(long intervalMinutes) {
        long ticks = Math.max(1L, intervalMinutes) * 60L * 20L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::pushAll, 20L * 30L, ticks);
    }

    /** 短い間に何度呼ばれても、まとめて1回だけ送る。 */
    void requestPush() {
        if (pushQueued) {
            return;
        }
        pushQueued = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pushQueued = false;
            pushAll();
        }, 40L);
    }

    void pushAll() {
        Player carrier = anyPlayer();
        if (carrier == null) {
            // 送る足がない。次に誰か入ってきたときに送り直す（DomChatBukkit の join で拾う）
            return;
        }
        Map<String, String[]> members = towny.snapshot();
        Map<String, List<String>> allies = towny.allies();
        long generation = System.currentTimeMillis();

        List<Map.Entry<String, String[]>> entries = new ArrayList<>(members.entrySet());
        int total = entries.size();
        try {
            if (total == 0) {
                plugin.sendTowny(carrier, TownyWire.snapshot(generation, true, true, Map.of(), allies));
                return;
            }
            for (int from = 0; from < total; from += CHUNK) {
                int to = Math.min(from + CHUNK, total);
                Map<String, String[]> part = new LinkedHashMap<>();
                for (Map.Entry<String, String[]> entry : entries.subList(from, to)) {
                    part.put(entry.getKey(), entry.getValue());
                }
                boolean first = from == 0;
                boolean last = to == total;
                plugin.sendTowny(carrier, TownyWire.snapshot(generation, first, last, part,
                        last ? allies : Map.of()));
            }
        } catch (IOException e) {
            plugin.getLogger().warning("所属表を組み立てられませんでした: " + e.getMessage());
        }
    }

    /** 1人分だけ送る。ログインしてきた人の所属をすぐ反映するため。 */
    void pushOne(Player player) {
        String[] membership = towny.membershipOf(player);
        try {
            plugin.sendTowny(player, TownyWire.delta(player.getName(),
                    membership[0], membership[1], membership[2]));
        } catch (IOException e) {
            plugin.getLogger().warning("所属を組み立てられませんでした: " + e.getMessage());
        }
    }

    private static Player anyPlayer() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            return player;
        }
        return null;
    }
}
