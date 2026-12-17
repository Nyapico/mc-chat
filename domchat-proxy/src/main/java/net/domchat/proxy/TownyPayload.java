package net.domchat.proxy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * domchat:towny を流れる電文。
 *
 * <p>バックエンド側（domchat-bukkit の TownyWire）と**同じ順序で読み書きすること**。
 * 片方だけ直すと所属表が壊れる。
 *
 * <pre>
 * SNAPSHOT  long gen, boolean first, boolean last,
 *           int n,  n*(UTF name, UTF town, UTF nation, UTF nationTag),
 *           int m,  m*(UTF nation, UTF alliesCsv)
 * DELTA     UTF name, UTF town, UTF nation, UTF nationTag
 * CHANNEL   UTF scope, UTF scopeKey, UTF message, boolean deliveredLocally
 * REQUEST   UTF scope, UTF message
 * </pre>
 *
 * <p>空文字は「所属なし」を表す。プラグインメッセージ1通の上限があるので、
 * SNAPSHOT は分割して送られてくる（first で作り直し、last で確定）。
 */
sealed interface TownyPayload {

    record Snapshot(long generation, boolean first, boolean last,
                    Map<String, Membership> members,
                    Map<String, List<String>> allies) implements TownyPayload {
    }

    record Delta(String name, Membership membership) implements TownyPayload {
    }

    record ChannelMessage(Scope scope, String scopeKey, String message,
                          boolean deliveredLocally) implements TownyPayload {
    }

    record Request(Scope scope, String message) implements TownyPayload {
    }

    static TownyPayload decode(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            String type = in.readUTF();
            switch (type) {
                case "SNAPSHOT" -> {
                    long generation = in.readLong();
                    boolean first = in.readBoolean();
                    boolean last = in.readBoolean();
                    int count = in.readInt();
                    Map<String, Membership> members = new LinkedHashMap<>();
                    for (int i = 0; i < count; i++) {
                        String name = in.readUTF();
                        members.put(name, new Membership(
                                blankToNull(in.readUTF()), blankToNull(in.readUTF()), blankToNull(in.readUTF())));
                    }
                    int nations = in.readInt();
                    Map<String, List<String>> allies = new LinkedHashMap<>();
                    for (int i = 0; i < nations; i++) {
                        String nation = in.readUTF();
                        allies.put(nation, splitCsv(in.readUTF()));
                    }
                    return new Snapshot(generation, first, last, members, allies);
                }
                case "DELTA" -> {
                    String name = in.readUTF();
                    return new Delta(name, new Membership(
                            blankToNull(in.readUTF()), blankToNull(in.readUTF()), blankToNull(in.readUTF())));
                }
                case "CHANNEL" -> {
                    Scope scope = Scope.of(in.readUTF());
                    String scopeKey = in.readUTF();
                    String message = in.readUTF();
                    boolean deliveredLocally = in.readBoolean();
                    if (scope == null || scopeKey.isEmpty() || message.isEmpty()) {
                        return null;
                    }
                    return new ChannelMessage(scope, scopeKey, message, deliveredLocally);
                }
                case "REQUEST" -> {
                    Scope scope = Scope.of(in.readUTF());
                    String message = in.readUTF();
                    if (scope == null || message.isEmpty()) {
                        return null;
                    }
                    return new Request(scope, message);
                }
                default -> {
                    return null;
                }
            }
        }
    }

    /** proxy 側では SelfTest でしか使わないが、形式を1か所で持つために置いている。 */
    static byte[] encode(TownyPayload payload) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            switch (payload) {
                case Snapshot snapshot -> {
                    out.writeUTF("SNAPSHOT");
                    out.writeLong(snapshot.generation());
                    out.writeBoolean(snapshot.first());
                    out.writeBoolean(snapshot.last());
                    out.writeInt(snapshot.members().size());
                    for (Map.Entry<String, Membership> entry : snapshot.members().entrySet()) {
                        out.writeUTF(entry.getKey());
                        out.writeUTF(nullToBlank(entry.getValue().town()));
                        out.writeUTF(nullToBlank(entry.getValue().nation()));
                        out.writeUTF(nullToBlank(entry.getValue().nationTag()));
                    }
                    out.writeInt(snapshot.allies().size());
                    for (Map.Entry<String, List<String>> entry : snapshot.allies().entrySet()) {
                        out.writeUTF(entry.getKey());
                        out.writeUTF(String.join(",", entry.getValue()));
                    }
                }
                case Delta delta -> {
                    out.writeUTF("DELTA");
                    out.writeUTF(delta.name());
                    out.writeUTF(nullToBlank(delta.membership().town()));
                    out.writeUTF(nullToBlank(delta.membership().nation()));
                    out.writeUTF(nullToBlank(delta.membership().nationTag()));
                }
                case ChannelMessage channel -> {
                    out.writeUTF("CHANNEL");
                    out.writeUTF(channel.scope().name());
                    out.writeUTF(channel.scopeKey());
                    out.writeUTF(channel.message());
                    out.writeBoolean(channel.deliveredLocally());
                }
                case Request request -> {
                    out.writeUTF("REQUEST");
                    out.writeUTF(request.scope().name());
                    out.writeUTF(request.message());
                }
            }
        }
        return buffer.toByteArray();
    }

    private static String nullToBlank(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static List<String> splitCsv(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.isEmpty()) {
            return result;
        }
        for (String part : value.split(",")) {
            if (!part.isEmpty()) {
                result.add(part);
            }
        }
        return result;
    }
}
