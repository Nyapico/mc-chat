package net.domchat.proxy;

/**
 * 誰がどの町・どの国に居るか。所属していない項目は null。
 *
 * <p>Towny が動いているのは main だけなので、この情報は main から送られてくる。
 */
record Membership(String town, String nation, String nationTag) {

    static final Membership NONE = new Membership(null, null, null);

    /** 表示に使う国の呼び名。タグが設定されていなければ国名をそのまま使う。 */
    String nationLabel() {
        if (nation == null) {
            return null;
        }
        return nationTag == null || nationTag.isEmpty() ? nation : nationTag;
    }

    boolean isEmpty() {
        return town == null && nation == null;
    }
}
