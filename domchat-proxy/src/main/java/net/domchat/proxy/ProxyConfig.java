package net.domchat.proxy;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * plugins/domchat/config.yml を読む。
 * snakeyaml は velocity 本体に同梱されている（再配置されていないことを確認済み）。
 */
final class ProxyConfig {

    private static final String DEFAULT_CHAT = "&8[&b%server%&8]&r <%player%> %message%";
    private static final String DEFAULT_JOIN = "&8[&b%server%&8]&r &e%player% が参加しました";
    private static final String DEFAULT_QUIT = "&8[&b%server%&8]&r &e%player% が退出しました";
    private static final String DEFAULT_NATION_PREFIX = "&6[%nationtag%]&r ";
    private static final String DEFAULT_TOWN_CHAT = "&f[&3TC&f]&r %nationprefix%<%player%> &b%message%";
    private static final String DEFAULT_NATION_CHAT = "&f[&6NC&f]&r %nationprefix%<%player%> &e%message%";
    private static final String DEFAULT_ALLIANCE_CHAT = "&f[&dAC&f]&r %nationprefix%<%player%> &d%message%";
    private static final String DEFAULT_NO_MEMBERSHIP = "&c所属している町・国がありません";
    private static final String DEFAULT_DISCORD_FORMAT = "&9[Discord]&r <%player%> %message%";

    record Discord(boolean enabled, String channelId, Set<String> servers, boolean presence,
                   boolean inbound, int pollSeconds, String inboundFormat, boolean webhook) {
        static Discord disabled() {
            return new Discord(false, "", Set.of(), false, false, 2, DEFAULT_DISCORD_FORMAT, true);
        }

        static Discord read(Object value) {
            if (!(value instanceof Map<?, ?> map) || !Boolean.TRUE.equals(map.get("enabled"))) return disabled();
            try {
                String channel = String.valueOf(map.get("channel-id"));
                if (!channel.matches("[0-9]{17,20}") || !(map.get("servers") instanceof Collection<?> list))
                    return disabled();
                Set<String> servers = new LinkedHashSet<>();
                for (Object item : list) {
                    if (!(item instanceof String name) || name.isBlank()) return disabled();
                    servers.add(name.toLowerCase(Locale.ROOT));
                }
                Object webhook = map.containsKey("webhook") ? map.get("webhook") : true;
                Object presence = map.containsKey("presence") ? map.get("presence") : true;
                Object inbound = map.containsKey("inbound") ? map.get("inbound") : true;
                Object poll = map.containsKey("poll-seconds") ? map.get("poll-seconds") : 2;
                Object format = map.containsKey("inbound-format") ? map.get("inbound-format") : DEFAULT_DISCORD_FORMAT;
                if (!(webhook instanceof Boolean w) || !(presence instanceof Boolean p) || !(inbound instanceof Boolean i)
                        || !(poll instanceof Number n) || !Double.isFinite(n.doubleValue())
                        || n.doubleValue() != Math.rint(n.doubleValue())
                        || !(format instanceof String f) || f.isBlank()) return disabled();
                int seconds = (int) Math.max(1, Math.min(30, n.doubleValue()));
                return new Discord(true, channel, java.util.Collections.unmodifiableSet(servers), p, i, seconds, f, w);
            } catch (RuntimeException ignored) {
                return disabled();
            }
        }
    }

    /** 小文字にしたサーバー名 -> 表示タグ。 */
    private final Map<String, String> tags;
    /** 小文字にしたサーバー名。 */
    private final Set<String> ignored;
    private final String chatFormat;
    private final String joinFormat;
    private final String quitFormat;
    private final String nationPrefixFormat;
    private final Map<Scope, String> channelFormats;
    private final String noMembershipMessage;
    private final Discord discord;

    private ProxyConfig(Map<String, String> tags, Set<String> ignored,
                        String chatFormat, String joinFormat, String quitFormat,
                        String nationPrefixFormat, Map<Scope, String> channelFormats,
                        String noMembershipMessage, Discord discord) {
        this.tags = tags;
        this.ignored = ignored;
        this.chatFormat = chatFormat;
        this.joinFormat = joinFormat;
        this.quitFormat = quitFormat;
        this.nationPrefixFormat = nationPrefixFormat;
        this.channelFormats = channelFormats;
        this.noMembershipMessage = noMembershipMessage;
        this.discord = discord;
    }

    static ProxyConfig load(Path dataDirectory, Logger logger) {
        Path file = dataDirectory.resolve("config.yml");
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(dataDirectory);
                try (InputStream bundled = ProxyConfig.class.getResourceAsStream("/config.yml")) {
                    if (bundled == null) {
                        throw new IllegalStateException("jar の中に config.yml がありません");
                    }
                    Files.copy(bundled, file);
                }
                logger.info("config.yml を書き出しました: {}", file);
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                Object loaded = new Yaml().load(reader);
                if (!(loaded instanceof Map<?, ?> root)) {
                    throw new IllegalStateException("config.yml の中身が読めません");
                }
                return fromMap(root);
            }
        } catch (Exception | LinkageError e) {
            // snakeyaml は velocity 本体のものを借りている。読めなくてもチャットは止めない
            logger.warn("config.yml を読めませんでした。既定値で動きます: {}", e.toString());
            return fromMap(Map.of());
        }
    }

    private static ProxyConfig fromMap(Map<?, ?> root) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (root.get("servers") instanceof Map<?, ?> servers) {
            for (Map.Entry<?, ?> entry : servers.entrySet()) {
                String name = String.valueOf(entry.getKey());
                tags.put(name.toLowerCase(Locale.ROOT), String.valueOf(entry.getValue()));
            }
        }
        Set<String> ignored = new LinkedHashSet<>();
        if (root.get("ignored-servers") instanceof Collection<?> list) {
            for (Object value : list) {
                ignored.add(String.valueOf(value).toLowerCase(Locale.ROOT));
            }
        }
        Map<?, ?> formats = root.get("formats") instanceof Map<?, ?> map ? map : Map.of();
        Map<Scope, String> channelFormats = new LinkedHashMap<>();
        channelFormats.put(Scope.TOWN, text(formats.get("town-chat"), DEFAULT_TOWN_CHAT));
        channelFormats.put(Scope.NATION, text(formats.get("nation-chat"), DEFAULT_NATION_CHAT));
        channelFormats.put(Scope.ALLIANCE, text(formats.get("alliance-chat"), DEFAULT_ALLIANCE_CHAT));
        return new ProxyConfig(tags, ignored,
                text(formats.get("chat"), DEFAULT_CHAT),
                text(formats.get("join"), DEFAULT_JOIN),
                text(formats.get("quit"), DEFAULT_QUIT),
                text(formats.get("nation-prefix"), DEFAULT_NATION_PREFIX),
                channelFormats,
                text(formats.get("no-membership"), DEFAULT_NO_MEMBERSHIP), Discord.read(root.get("discord")));
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    /** config に無いサーバーはサーバー名をそのままタグにする。 */
    String tag(String serverName) {
        return tags.getOrDefault(serverName.toLowerCase(Locale.ROOT), serverName);
    }

    boolean isIgnored(String serverName) {
        return ignored.contains(serverName.toLowerCase(Locale.ROOT));
    }

    Set<String> serverNames() {
        return tags.keySet();
    }

    Set<String> ignoredServers() {
        return ignored;
    }

    String chatFormat() {
        return chatFormat;
    }

    String joinFormat() {
        return joinFormat;
    }

    String quitFormat() {
        return quitFormat;
    }

    String nationPrefixFormat() {
        return nationPrefixFormat;
    }

    String channelFormat(Scope scope) {
        return channelFormats.get(scope);
    }

    String noMembershipMessage() {
        return noMembershipMessage;
    }

    Discord discord() { return discord; }

    boolean discordServer(String serverName) {
        String name = serverName.toLowerCase(Locale.ROOT);
        return discord.enabled() && discord.servers().contains(name) && !isIgnored(name);
    }
}
