package net.domchat.proxy;

import java.util.Locale;

/** チャンネルの配信範囲。電文では名前をそのまま UTF で送る。 */
enum Scope {
    TOWN,
    NATION,
    ALLIANCE;

    static Scope of(String wire) {
        try {
            return valueOf(wire.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
