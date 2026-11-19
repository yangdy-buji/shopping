package com.yuanyuan.spi.trend;

import java.util.regex.Pattern;

/** 信号文本里的个人信息形态（邮箱、北美电话）：提供方据此丢弃摘录，TCK 据此断言（选品页「数据与隐私」）。纯 JDK。 */
public final class TextGuards {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE =
            Pattern.compile("(?<!\\d)(?:\\+?1[\\s.-]?)?\\(?\\d{3}\\)?[\\s.-]?\\d{3}[\\s.-]?\\d{4}(?!\\d)");

    private TextGuards() {}

    /** 文本里有邮箱或电话形态。 */
    public static boolean looksLikePii(String text) {
        return text != null
                && (EMAIL.matcher(text).find() || PHONE.matcher(text).find());
    }

    /** 有个人信息形态时返回空串，否则原样。 */
    public static String dropIfPii(String text) {
        return looksLikePii(text) ? "" : (text == null ? "" : text);
    }
}
