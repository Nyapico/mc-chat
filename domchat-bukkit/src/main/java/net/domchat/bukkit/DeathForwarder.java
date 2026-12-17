package net.domchat.bukkit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 死亡文を日本語にして proxy の Discord 中継へ渡す（1.4.0）。
 *
 * <p>サーバーは en_us しか持たないので、ja_jp から死亡文・エンティティ名・アイテム名だけを
 * 抜いた lang/ja_jp.tsv を同梱して、翻訳キーから自前で組み立てる。
 * 電文は domchat:discordpublic の版番号 2（版番号 1 は全体チャット）。
 */
final class DeathForwarder implements Listener {

    private static final Pattern ARG = Pattern.compile("%(?:(\\d+)\\$)?([sd%])");
    private static final Pattern LEGACY = Pattern.compile("§[0-9a-fk-orx]", Pattern.CASE_INSENSITIVE);

    private final DomChatBukkit plugin;
    private final Map<String, String> ja;

    DeathForwarder(DomChatBukkit plugin) {
        this(plugin, load(plugin));
    }

    /** 試験用。訳語表を直接渡す。 */
    DeathForwarder(DomChatBukkit plugin, Map<String, String> ja) {
        this.plugin = plugin;
        this.ja = ja;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Component message = event.deathMessage();
        // 他のプラグインが死亡文を消したときは、その意図どおり送らない
        if (message == null) return;
        String text = LEGACY.matcher(render(message)).replaceAll("").strip();
        if (text.isEmpty()) return;
        if (text.length() > 1000) text = text.substring(0, 1000);
        Player player = event.getPlayer();
        try {
            UUID id = UUID.randomUUID(), uuid = player.getUniqueId();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeByte(2);
                out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
                out.writeLong(uuid.getMostSignificantBits()); out.writeLong(uuid.getLeastSignificantBits());
                out.writeUTF(text);
            }
            player.sendPluginMessage(plugin, PublicDiscordForwarder.CHANNEL, bytes.toByteArray());
            plugin.debug("death -> discord: " + text);
        } catch (IOException ignored) {
            plugin.getLogger().warning("Death Discord payload rejected");
        }
    }

    String render(Component component) {
        StringBuilder out = new StringBuilder();
        append(out, component, 0);
        return out.toString();
    }

    private void append(StringBuilder out, Component component, int depth) {
        if (depth > 16) return;
        if (component instanceof TextComponent text) {
            out.append(text.content());
        } else if (component instanceof TranslatableComponent translatable) {
            out.append(translate(translatable, depth));
        } else {
            out.append(PlainTextComponentSerializer.plainText().serialize(component.children(List.of())));
        }
        for (Component child : component.children()) append(out, child, depth + 1);
    }

    /** %s / %1$s / %% だけを扱う。訳が無いキーは fallback、それも無ければキーをそのまま出す。 */
    private String translate(TranslatableComponent component, int depth) {
        String format = ja.get(component.key());
        if (format == null) format = component.fallback() != null ? component.fallback() : component.key();
        List<TranslationArgument> args = component.arguments();
        Matcher m = ARG.matcher(format);
        StringBuilder out = new StringBuilder();
        int next = 0;
        while (m.find()) {
            String replacement;
            if ("%".equals(m.group(2))) {
                replacement = "%";
            } else {
                int index = m.group(1) != null ? Integer.parseInt(m.group(1)) - 1 : next++;
                replacement = index >= 0 && index < args.size() ? argument(args.get(index), depth) : "";
            }
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    private String argument(TranslationArgument argument, int depth) {
        if (argument.value() instanceof Component component) {
            StringBuilder out = new StringBuilder();
            append(out, component, depth + 1);
            return out.toString();
        }
        return String.valueOf(argument.value());
    }

    private static Map<String, String> load(DomChatBukkit plugin) {
        Map<String, String> map = new HashMap<>();
        try (InputStream in = plugin.getResource("lang/ja_jp.tsv")) {
            if (in == null) throw new IOException("missing");
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null; ) {
                int tab = line.indexOf('\t');
                if (tab > 0 && !line.startsWith("#")) map.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException e) {
            plugin.getLogger().warning("lang/ja_jp.tsv を読めません。死亡文は翻訳キーのまま送ります");
        }
        return map;
    }
}
