package net.domchat.proxy;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * サーバーを立てずに走らせる検証。
 *
 * <pre>
 *   java -cp dist/domchat-proxy-&lt;version&gt;.jar:/opt/minecraft/libs/velocity-4.0.0.jar \
 *        net.domchat.proxy.SelfTest
 * </pre>
 *
 * <p>見るのは3つ。電文が往復できるか、所属の判定が合っているか、書式の差し込みが崩れないか。
 * Velocity の API には触らないので、proxy を動かさずに確認できる。
 */
public final class SelfTest {

    private static int ok;
    private static int ng;

    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("domchat-selftest");
        payloads();
        registry(work);
        formats(work);

        System.out.printf("%n== selftest: OK %d / NG %d%n", ok, ng);
        if (ng > 0) {
            System.exit(1);
        }
    }

    // --- 電文 ---------------------------------------------------------------

    private static void payloads() throws Exception {
        section("電文");

        Map<String, Membership> members = Map.of(
                "player_one", new Membership("ドムの町", "ドムクラフト国", "DOM"),
                "nomad", new Membership(null, null, null));
        TownyPayload.Snapshot snapshot = new TownyPayload.Snapshot(7L, true, false, members,
                Map.of("ドムクラフト国", List.of("隣国")));
        TownyPayload back = TownyPayload.decode(TownyPayload.encode(snapshot));
        check("SNAPSHOT が往復する", back instanceof TownyPayload.Snapshot s
                && s.generation() == 7L && s.first() && !s.last()
                && "DOM".equals(s.members().get("player_one").nationTag())
                && s.allies().get("ドムクラフト国").contains("隣国"));
        check("所属なしは null で戻る", back instanceof TownyPayload.Snapshot s
                && s.members().get("nomad").isEmpty());

        TownyPayload delta = TownyPayload.decode(TownyPayload.encode(
                new TownyPayload.Delta("player_one", new Membership("ドムの町", "ドムクラフト国", ""))));
        check("DELTA が往復する", delta instanceof TownyPayload.Delta d
                && "ドムの町".equals(d.membership().town())
                && d.membership().nationTag() == null);

        TownyPayload channel = TownyPayload.decode(TownyPayload.encode(
                new TownyPayload.ChannelMessage(Scope.NATION, "ドムクラフト国", "集合", true)));
        check("CHANNEL が往復する", channel instanceof TownyPayload.ChannelMessage c
                && c.scope() == Scope.NATION && "集合".equals(c.message()) && c.deliveredLocally());

        TownyPayload request = TownyPayload.decode(TownyPayload.encode(
                new TownyPayload.Request(Scope.TOWN, "いま hub")));
        check("REQUEST が往復する", request instanceof TownyPayload.Request r
                && r.scope() == Scope.TOWN && "いま hub".equals(r.message()));

        check("知らない型は捨てる", TownyPayload.decode(bytes("NOPE")) == null);
    }

    // --- 所属表 -------------------------------------------------------------

    private static void registry(Path work) throws Exception {
        section("所属表");

        Path dir = work.resolve("registry");
        Files.createDirectories(dir);
        MembershipRegistry registry = MembershipRegistry.load(dir, LoggerFactory.getLogger("selftest"));

        // 分割して届く。last が来るまで反映しない
        registry.applySnapshot(new TownyPayload.Snapshot(1L, true, false,
                Map.of("player_one", new Membership("ドムの町", "ドムクラフト国", "DOM")), Map.of()));
        check("last が来るまで反映しない", registry.size() == 0);

        registry.applySnapshot(new TownyPayload.Snapshot(1L, false, true,
                Map.of("player_two", new Membership("かまぼこ村", "隣国", "NEXT"),
                        "nomad", new Membership(null, null, null)),
                Map.of("ドムクラフト国", List.of("隣国"))));
        check("last で確定する", registry.size() == 3);
        check("国タグを引ける", registry.of("miyamegmilk")
                .map(Membership::nationLabel).orElse("").equals("DOM"));
        check("MCID の大小を無視する", registry.of("MIYAMEGMILK").isPresent());

        check("TOWN は同じ町だけ", registry.inScope(Scope.TOWN, "ドムの町", "player_one")
                && !registry.inScope(Scope.TOWN, "ドムの町", "player_two"));
        check("NATION は同じ国だけ", registry.inScope(Scope.NATION, "ドムクラフト国", "player_one")
                && !registry.inScope(Scope.NATION, "ドムクラフト国", "player_two"));
        check("ALLIANCE は同盟国も入る", registry.inScope(Scope.ALLIANCE, "ドムクラフト国", "player_two"));
        check("ALLIANCE は片方向の登録を勝手に広げない",
                !registry.inScope(Scope.ALLIANCE, "隣国", "player_one"));
        check("無所属はどこにも入らない", !registry.inScope(Scope.NATION, "ドムクラフト国", "nomad")
                && !registry.inScope(Scope.TOWN, "ドムの町", "nomad"));
        check("知らない人はどこにも入らない", !registry.inScope(Scope.NATION, "ドムクラフト国", "unknown"));

        check("送信要求の宛先を引ける", "ドムクラフト国".equals(registry.scopeKeyFor(Scope.NATION, "player_one"))
                && "ドムの町".equals(registry.scopeKeyFor(Scope.TOWN, "player_one")));
        check("無所属は宛先なし", registry.scopeKeyFor(Scope.NATION, "nomad") == null
                && registry.scopeKeyFor(Scope.NATION, "unknown") == null);

        // 消えた人はスナップショットから外れる
        registry.applySnapshot(new TownyPayload.Snapshot(2L, true, true,
                Map.of("player_one", new Membership("ドムの町", "ドムクラフト国", "DOM")), Map.of()));
        check("スナップショットに居ない人は消える", registry.size() == 1
                && registry.of("player_two").isEmpty());

        registry.applyDelta("player_two", new Membership("かまぼこ村", "隣国", "NEXT"));
        check("DELTA で1人だけ足せる", registry.of("player_two").isPresent());
        registry.applyDelta("player_two", Membership.NONE);
        check("DELTA で抜けたことも反映できる", registry.of("player_two").isEmpty());

        MembershipRegistry reloaded = MembershipRegistry.load(dir, LoggerFactory.getLogger("selftest"));
        check("再起動しても所属表が残る", reloaded.of("player_one")
                .map(Membership::nation).orElse("").equals("ドムクラフト国"));
    }

    // --- 書式 ---------------------------------------------------------------

    private static void formats(Path work) throws Exception {
        section("書式");

        Path dir = work.resolve("formats");
        Files.createDirectories(dir);
        ProxyConfig config = ProxyConfig.load(dir, LoggerFactory.getLogger("selftest"));
        Formats formats = new Formats(config);
        PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();

        Membership member = new Membership("ドムの町", "ドムクラフト国", "DOM");
        String withNation = plain.serialize(formats.chat("main", "player_one", "こんにちは", member));
        check("全体チャットに国名が付く: " + withNation,
                withNation.equals("[main] [DOM] <player_one> こんにちは"));

        String withoutNation = plain.serialize(formats.chat("hub", "nomad", "こんにちは", Membership.NONE));
        check("無所属なら国名の節ごと消える: " + withoutNation,
                withoutNation.equals("[hub] <nomad> こんにちは"));

        String tagless = plain.serialize(
                formats.chat("main", "player_one", "やあ", new Membership("ドムの町", "ドムクラフト国", null)));
        check("国タグ未設定なら国名を出す: " + tagless,
                tagless.equals("[main] [ドムクラフト国] <player_one> やあ"));

        String town = plain.serialize(formats.channel(Scope.TOWN, "player_one", "集合", member));
        check("タウンチャットの1行: " + town, town.equals("[TC] [DOM] <player_one> 集合"));

        String nation = plain.serialize(formats.channel(Scope.NATION, "player_one", "集合", member));
        check("ネーションチャットの1行: " + nation, nation.equals("[NC] [DOM] <player_one> 集合"));

        String colored = plain.serialize(formats.chat("main", "player_one", "&cあか", member));
        check("本文の色コードは効かせない: " + colored,
                colored.equals("[main] [DOM] <player_one> &cあか"));

        String injected = plain.serialize(
                formats.chat("main", "player_one", "%player% %nationprefix%", member));
        check("本文の差し込み記号は展開しない: " + injected,
                injected.equals("[main] [DOM] <player_one> %player% %nationprefix%"));
    }

    // --- 道具 ---------------------------------------------------------------

    private static byte[] bytes(String type) throws Exception {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(buffer)) {
            out.writeUTF(type);
        }
        return buffer.toByteArray();
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("== " + name);
    }

    private static void check(String label, boolean passed) {
        if (passed) {
            ok++;
            System.out.println("  OK   " + label);
        } else {
            ng++;
            System.out.println("  NG   " + label);
        }
    }

    private SelfTest() {
    }
}
