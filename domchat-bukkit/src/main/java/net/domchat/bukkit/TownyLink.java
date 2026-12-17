package net.domchat.bukkit;

import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Resident;
import com.palmergames.bukkit.towny.object.Town;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Towny の読み取りをここだけに閉じる。
 *
 * <p>Towny が入っていないサーバー（hub / sigen）では**このクラスに触らない**。
 * 触ると NoClassDefFoundError になる。呼ぶ前に {@link DomChatBukkit#hasPlugin(String)} で確かめること。
 */
final class TownyLink {

    /** {町, 国, 国タグ}。所属していないところは null。 */
    String[] membershipOf(Player player) {
        Resident resident = TownyAPI.getInstance().getResident(player);
        return resident == null ? new String[] {null, null, null} : membershipOf(resident);
    }

    String townOf(Player player) {
        return membershipOf(player)[0];
    }

    String nationOf(Player player) {
        return membershipOf(player)[1];
    }

    /** 全住民の所属。MCID -> {町, 国, 国タグ}。 */
    Map<String, String[]> snapshot() {
        Map<String, String[]> members = new LinkedHashMap<>();
        for (Resident resident : TownyAPI.getInstance().getResidents()) {
            String name = resident.getName();
            if (name == null || name.isEmpty()) {
                continue;
            }
            members.put(name, membershipOf(resident));
        }
        return members;
    }

    /** 国 -> 同盟国。 */
    Map<String, List<String>> allies() {
        Map<String, List<String>> allies = new LinkedHashMap<>();
        for (Nation nation : TownyAPI.getInstance().getNations()) {
            List<String> names = new ArrayList<>();
            for (Nation ally : nation.getAllies()) {
                names.add(ally.getName());
            }
            allies.put(nation.getName(), names);
        }
        return allies;
    }

    private String[] membershipOf(Resident resident) {
        Town town = resident.getTownOrNull();
        Nation nation = resident.getNationOrNull();
        return new String[] {
                town == null ? null : town.getName(),
                nation == null ? null : nation.getName(),
                nation == null ? null : emptyToNull(nation.getTag())
        };
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
