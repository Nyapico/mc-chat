package net.domchat.bukkit;

import com.palmergames.bukkit.towny.event.DeleteNationEvent;
import com.palmergames.bukkit.towny.event.DeleteTownEvent;
import com.palmergames.bukkit.towny.event.NationAddTownEvent;
import com.palmergames.bukkit.towny.event.NationRemoveTownEvent;
import com.palmergames.bukkit.towny.event.RenameNationEvent;
import com.palmergames.bukkit.towny.event.RenameTownEvent;
import com.palmergames.bukkit.towny.event.TownAddResidentEvent;
import com.palmergames.bukkit.towny.event.TownRemoveResidentEvent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 所属が変わったら proxy へ送り直す（main 専用）。
 *
 * <p>どのイベントでも全体を送り直す。細かい差分を作るより、まとめて送るほうが取りこぼさない。
 * 短い間に何度も起きても {@link MembershipPusher#requestPush()} が1回にまとめる。
 */
final class TownyRefreshListener implements Listener {

    private final MembershipPusher pusher;

    TownyRefreshListener(MembershipPusher pusher) {
        this.pusher = pusher;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        pusher.pushOne(event.getPlayer());
        if (Bukkit.getOnlinePlayers().size() <= 1) {
            // 誰も居ない間に町や国が消えていることがある（Towny の日次処理など）。
            // 送る足ができたところで全体を送り直す
            pusher.requestPush();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTownAddResident(TownAddResidentEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTownRemoveResident(TownRemoveResidentEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNationAddTown(NationAddTownEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onNationRemoveTown(NationRemoveTownEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRenameTown(RenameTownEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRenameNation(RenameNationEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeleteTown(DeleteTownEvent event) {
        pusher.requestPush();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeleteNation(DeleteNationEvent event) {
        pusher.requestPush();
    }
}
