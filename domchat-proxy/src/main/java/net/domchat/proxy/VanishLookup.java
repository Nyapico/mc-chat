package net.domchat.proxy;

import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * domvanish が入っていれば、その人が vanish 中かを訊く。
 *
 * <p><b>コンパイル時に domvanish へ依存しない。</b> 名前で読み、無ければ常に false を返す
 * （build.sh の依存を増やさず、どちらを先に入れても動くようにするため）。
 * 失敗したら一度だけ記録して、以後は訊きに行かない。
 */
final class VanishLookup {

    private static final String TARGET = "net.domcraft.domvanish.proxy.DomVanishProxy";
    private static final String METHOD = "isVanishedStatic";

    private final Logger logger;
    private volatile Method method;
    private volatile boolean unavailable;

    VanishLookup(Logger logger) {
        this.logger = logger;
    }

    boolean isVanished(UUID uuid) {
        if (uuid == null || unavailable) return false;
        Method m = method;
        if (m == null) {
            synchronized (this) {
                if (unavailable) return false;
                if (method == null) {
                    try {
                        method = Class.forName(TARGET).getMethod(METHOD, UUID.class);
                    } catch (ClassNotFoundException e) {
                        unavailable = true;
                        logger.info("domchat: domvanish が無いので vanish の確認は行わない");
                        return false;
                    } catch (Throwable t) {
                        unavailable = true;
                        logger.warn("domchat: domvanish の {} が読めなかった: {}", METHOD, t.toString());
                        return false;
                    }
                }
                m = method;
            }
        }
        try {
            return Boolean.TRUE.equals(m.invoke(null, uuid));
        } catch (Throwable t) {
            unavailable = true;
            logger.warn("domchat: vanish の確認に失敗した。以後は確認しない: {}", t.toString());
            return false;
        }
    }
}
