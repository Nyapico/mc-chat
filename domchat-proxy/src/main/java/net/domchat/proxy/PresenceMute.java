package net.domchat.proxy;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「参加・退出の表示を切っている人」の名簿。
 *
 * <p>入退出の行は proxy が配っているので、受け取らない設定もここで持つ。
 * plugins/domchat/presence-off.yml に UUID で残すので、再起動しても設定は続く。
 * 既定は「表示する」（いままでの動きのまま）。
 */
final class PresenceMute {

    private static final String FILE_NAME = "presence-off.yml";

    private final Set<UUID> muted = ConcurrentHashMap.newKeySet();
    private final Path file;
    private final Logger logger;

    private PresenceMute(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    static PresenceMute load(Path dataDirectory, Logger logger) {
        PresenceMute mute = new PresenceMute(dataDirectory.resolve(FILE_NAME), logger);
        mute.read();
        return mute;
    }

    boolean isMuted(UUID uuid) {
        return muted.contains(uuid);
    }

    /** @return 切り替えたあとの状態（true = 表示する） */
    boolean toggle(UUID uuid) {
        boolean nowShown = muted.remove(uuid);
        if (!nowShown) {
            muted.add(uuid);
        }
        save();
        return nowShown;
    }

    void set(UUID uuid, boolean shown) {
        if (shown) {
            muted.remove(uuid);
        } else {
            muted.add(uuid);
        }
        save();
    }

    int size() {
        return muted.size();
    }

    private synchronized void save() {
        List<String> ids = new ArrayList<>();
        muted.forEach(uuid -> ids.add(uuid.toString()));
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(FILE_NAME + ".tmp");
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(java.util.Map.of("muted", ids), writer);
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception | LinkageError e) {
            // 保存できなくても表示の制御は続く（次の切り替えで書き直す）
            logger.warn("domchat: {} を保存できませんでした: {}", FILE_NAME, e.toString());
        }
    }

    private void read() {
        if (Files.notExists(file)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            if (loaded instanceof java.util.Map<?, ?> root && root.get("muted") instanceof List<?> list) {
                for (Object value : list) {
                    try {
                        muted.add(UUID.fromString(String.valueOf(value)));
                    } catch (IllegalArgumentException ignored) {
                        // 壊れた行は飛ばす
                    }
                }
            }
            logger.info("domchat: 入退出の表示を切っている人 {} 名を読みました", muted.size());
        } catch (Exception | LinkageError e) {
            logger.warn("domchat: {} を読めませんでした: {}", FILE_NAME, e.toString());
        }
    }
}
