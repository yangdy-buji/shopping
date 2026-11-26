package com.yuanyuan.channel.messaging.infrastructure.xs;

/**
 * 邮件地址的拆分：平台的地址可带显示名（{@code Jane <jane@example.com>}），xs 只收裸地址（它的校验不允许 {@code <>}、空白、逗号与引号）。
 * 不做完整的 RFC 5322 解析：显示名里带尖括号的极少见，按最后一对尖括号取地址。
 */
final class Addresses {

    private Addresses() {}

    /** 裸地址：有尖括号时取最后一对尖括号里的部分，否则原样（去首尾空白与换行）。 */
    static String bare(String value) {
        String v = singleLine(value).trim();
        int open = v.lastIndexOf('<');
        int close = v.lastIndexOf('>');
        if (open >= 0 && close > open) {
            return v.substring(open + 1, close).trim();
        }
        return v;
    }

    /** 显示名：尖括号前的部分（去引号）；没有时为 null（xs 用它自己的缺省显示名）。 */
    static String displayName(String value) {
        String v = singleLine(value).trim();
        int open = v.lastIndexOf('<');
        if (open <= 0 || v.lastIndexOf('>') < open) {
            return null;
        }
        String name = v.substring(0, open).trim();
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1).trim();
        }
        return name.isEmpty() ? null : name;
    }

    /** 粗检：恰好一个 @，两边非空，没有空白。只用于连接参数的自检；收件地址交给 xs 校验（不合法时回 INVALID_ARGUMENT）。 */
    static boolean looksLikeAddress(String v) {
        int at = v.indexOf('@');
        return at > 0
                && at == v.lastIndexOf('@')
                && at < v.length() - 1
                && v.chars().noneMatch(Character::isWhitespace);
    }

    static String singleLine(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n]+", " ");
    }
}
