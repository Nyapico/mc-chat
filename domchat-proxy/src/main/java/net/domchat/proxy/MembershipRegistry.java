package net.domchat.proxy;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 誰がどの町・どの国に居るかの表。
 *
 * <p>Towny が動いているのは main だけなので、この表は main から送られてくるものが正。
 * proxy だけ再起動したときに国名が消えないよう、plugins/domchat/members.yml に残す。
 * 所属が変わるのは main の中だけ＝そのとき main は必ず動いているので、
 * 「main が落ちている間に所属が変わって表が古くなる」ことは起こらない。
 */
final class MembershipRegistry {

    private static final String FILE_NAME = "members.yml";

    /** 小文字の MCID -> 所属。 */
    private final Map<String, Membership> members = new ConcurrentHashMap<>();
    /** 小文字の国名 -> 同盟国（小文字）。 */
    private final Map<String, List<String>> allies = new ConcurrentHashMap<>();

    private final Path file;
    private final Logger logger;

    /** 受信中のスナップショット。全部届いてから一気に差し替える。 */
    private long stagingGeneration = Long.MIN_VALUE;
    private Map<String, Membership> stagingMembers;
    private Map<String, List<String>> stagingAllies;

    private MembershipRegistry(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    static MembershipRegistry load(Path dataDirectory, Logger logger) {
        MembershipRegistry registry = new MembershipRegistry(dataDirectory.resolve(FILE_NAME), logger);
        registry.readFile();
        return registry;
    }

    Optional<Membership> of(String username) {
        if (username == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(members.get(username.toLowerCase(Locale.ROOT)));
    }

    /** 配信範囲に入っているか。scopeKey は町名または国名。 */
    boolean inScope(Scope scope, String scopeKey, String username) {
        Membership membership = members.get(username.toLowerCase(Locale.ROOT));
        if (membership == null || scopeKey == null) {
            return false;
        }
        String key = scopeKey.toLowerCase(Locale.ROOT);
        return switch (scope) {
            case TOWN -> lower(membership.town()).equals(key);
            case NATION -> lower(membership.nation()).equals(key);
            case ALLIANCE -> {
                String nation = lower(membership.nation());
                if (nation.isEmpty()) {
                    yield false;
                }
                yield nation.equals(key) || allies.getOrDefault(key, List.of()).contains(nation);
            }
        };
    }

    /** hub / sigen から届いた送信要求の宛先を決める。所属していなければ null。 */
    String scopeKeyFor(Scope scope, String username) {
        Membership membership = members.get(username.toLowerCase(Locale.ROOT));
        if (membership == null) {
            return null;
        }
        return switch (scope) {
            case TOWN -> membership.town();
            case NATION, ALLIANCE -> membership.nation();
        };
    }

    void applySnapshot(TownyPayload.Snapshot snapshot) {
        if (snapshot.first() || stagingMembers == null || stagingGeneration != snapshot.generation()) {
            stagingGeneration = snapshot.generation();
            stagingMembers = new LinkedHashMap<>();
            stagingAllies = new LinkedHashMap<>();
        }
        snapshot.members().forEach((name, membership) ->
                stagingMembers.put(name.toLowerCase(Locale.ROOT), membership));
        snapshot.allies().forEach((nation, list) -> {
            List<String> lowered = new ArrayList<>();
            for (String ally : list) {
                lowered.add(ally.toLowerCase(Locale.ROOT));
            }
            stagingAllies.put(nation.toLowerCase(Locale.ROOT), lowered);
        });

        if (!snapshot.last()) {
            return;
        }
        members.keySet().retainAll(stagingMembers.keySet());
        members.putAll(stagingMembers);
        allies.keySet().retainAll(stagingAllies.keySet());
        allies.putAll(stagingAllies);
        stagingMembers = null;
        stagingAllies = null;
        save();
        logger.info("domchat: 所属表を更新しました（{} 人 / {} 国）", members.size(), allies.size());
    }

    void applyDelta(String name, Membership membership) {
        String key = name.toLowerCase(Locale.ROOT);
        if (membership.isEmpty()) {
            members.remove(key);
        } else {
            members.put(key, membership);
        }
        save();
    }

    int size() {
        return members.size();
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    // --- 永続化 -------------------------------------------------------------

    synchronized void save() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, String> flatMembers = new LinkedHashMap<>();
        members.forEach((name, membership) -> flatMembers.put(name, String.join("|",
                nullToBlank(membership.town()), nullToBlank(membership.nation()),
                nullToBlank(membership.nationTag()))));
        Map<String, String> flatAllies = new LinkedHashMap<>();
        allies.forEach((nation, list) -> flatAllies.put(nation, String.join(",", list)));
        root.put("members", flatMembers);
        root.put("allies", flatAllies);
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(FILE_NAME + ".tmp");
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(root, writer);
            }
            Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception | LinkageError e) {
            // 書けなくてもチャットは止めない。次の push でまた保存を試みる
            logger.warn("domchat: {} を保存できませんでした: {}", FILE_NAME, e.toString());
        }
    }

    private void readFile() {
        if (Files.notExists(file)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            if (!(loaded instanceof Map<?, ?> root)) {
                return;
            }
            if (root.get("members") instanceof Map<?, ?> stored) {
                stored.forEach((name, value) -> {
                    String[] parts = split(String.valueOf(value), 3);
                    members.put(String.valueOf(name).toLowerCase(Locale.ROOT),
                            new Membership(blankToNull(parts[0]), blankToNull(parts[1]), blankToNull(parts[2])));
                });
            }
            if (root.get("allies") instanceof Map<?, ?> stored) {
                stored.forEach((nation, value) -> {
                    List<String> list = new ArrayList<>();
                    for (String ally : String.valueOf(value).split(",")) {
                        if (!ally.isEmpty()) {
                            list.add(ally.toLowerCase(Locale.ROOT));
                        }
                    }
                    allies.put(String.valueOf(nation).toLowerCase(Locale.ROOT), list);
                });
            }
            logger.info("domchat: 保存済みの所属表を読みました（{} 人 / {} 国）", members.size(), allies.size());
        } catch (Exception | LinkageError e) {
            logger.warn("domchat: {} を読めませんでした。main からの push を待ちます: {}", FILE_NAME, e.toString());
        }
    }

    private static String[] split(String value, int size) {
        String[] parts = value.split("\\|", -1);
        String[] result = new String[size];
        for (int i = 0; i < size; i++) {
            result[i] = i < parts.length ? parts[i] : "";
        }
        return result;
    }

    private static String nullToBlank(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
