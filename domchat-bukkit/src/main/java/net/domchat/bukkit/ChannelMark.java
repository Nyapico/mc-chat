package net.domchat.bukkit;

import java.util.UUID;

/**
 * 「いま処理している発言は町/国チャンネルのものだ」という印。
 *
 * <p>Paper は旧 AsyncPlayerChatEvent を発火したあと、**必ず**新 AsyncChatEvent も発火する
 * （ChatProcessor#process）。TownyChat が扱うのは旧イベントなので、印を付けておかないと
 * 町チャットの発言が {@link ChatForwarder} から全サーバーへ流れてしまう。
 *
 * <p>旧イベントと新イベントは同じスレッドで続けて処理されるので ThreadLocal で足りる。
 * 突き合わせに本文は使わない（TownyChat が色コードを差し込むことがあり、
 * 新イベント側で見える文字列と一致しなくなる＝漏れる）。発言者と時間だけを見る。
 * 途中でキャンセルされて印が残った場合は、同じ人の 0.2 秒以内の次の発言が1回中継されない
 * ——漏らすよりこちらの失敗のほうが軽い、という選び方をしている。
 */
final class ChannelMark {

    private static final long VALID_NANOS = 200_000_000L; // 0.2 秒

    private record Mark(UUID player, long at) {
    }

    private static final ThreadLocal<Mark> CURRENT = new ThreadLocal<>();

    static void set(UUID player) {
        CURRENT.set(new Mark(player, System.nanoTime()));
    }

    /** この人の発言がチャンネル発言として処理済みなら true。印は消える。 */
    static boolean consume(UUID player) {
        Mark mark = CURRENT.get();
        CURRENT.remove();
        if (mark == null) {
            return false;
        }
        return mark.player().equals(player) && System.nanoTime() - mark.at() < VALID_NANOS;
    }

    private ChannelMark() {
    }
}
