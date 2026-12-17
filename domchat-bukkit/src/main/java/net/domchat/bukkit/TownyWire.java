package net.domchat.bukkit;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * domchat:towny へ流す電文の組み立て。
 *
 * <p>proxy 側の {@code net.domchat.proxy.TownyPayload} と**同じ順序で読み書きすること**。
 * 片方だけ直すと所属表が壊れる。形式の説明は proxy 側に書いてある。
 */
final class TownyWire {

    static byte[] snapshot(long generation, boolean first, boolean last,
                           Map<String, String[]> members, Map<String, List<String>> allies)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF("SNAPSHOT");
            out.writeLong(generation);
            out.writeBoolean(first);
            out.writeBoolean(last);
            out.writeInt(members.size());
            for (Map.Entry<String, String[]> entry : members.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeUTF(blank(entry.getValue()[0]));
                out.writeUTF(blank(entry.getValue()[1]));
                out.writeUTF(blank(entry.getValue()[2]));
            }
            out.writeInt(allies.size());
            for (Map.Entry<String, List<String>> entry : allies.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeUTF(String.join(",", entry.getValue()));
            }
        }
        return buffer.toByteArray();
    }

    static byte[] delta(String name, String town, String nation, String nationTag) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF("DELTA");
            out.writeUTF(name);
            out.writeUTF(blank(town));
            out.writeUTF(blank(nation));
            out.writeUTF(blank(nationTag));
        }
        return buffer.toByteArray();
    }

    static byte[] channel(Scope scope, String scopeKey, String message, boolean deliveredLocally)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF("CHANNEL");
            out.writeUTF(scope.name());
            out.writeUTF(scopeKey);
            out.writeUTF(message);
            out.writeBoolean(deliveredLocally);
        }
        return buffer.toByteArray();
    }

    static byte[] request(Scope scope, String message) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF("REQUEST");
            out.writeUTF(scope.name());
            out.writeUTF(message);
        }
        return buffer.toByteArray();
    }

    private static String blank(String value) {
        return value == null ? "" : value;
    }

    private TownyWire() {
    }
}
