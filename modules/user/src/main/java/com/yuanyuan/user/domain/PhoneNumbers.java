package com.yuanyuan.user.domain;

import java.util.regex.Pattern;

/**
 * 买家手机号规范化与掩码（中国站 cn-#12、cn-#27）：库里与验证码挑战一律存 E.164。
 *
 * <ul>
 *   <li>中国站只收中国大陆手机号：{@code 13800138000}、{@code +86 138 0013 8000}、{@code 86-138-0013-8000} 都规范成 {@code +8613800138000}；
 *   <li>其他站点只收已带国家码的 E.164（{@code +} 加 7–15 位数字）。
 * </ul>
 * 空格、短横线、括号与点号忽略；其他字符一律不合法。
 */
public final class PhoneNumbers {

    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-().]");
    private static final Pattern CN_NATIONAL = Pattern.compile("^1[3-9]\\d{9}$");
    /** 142 号段工信部没有分配给任何运营商：只给测试账号用（cn-#157）。 */
    private static final Pattern CN_TEST = Pattern.compile("^\\+86142\\d{8}$");

    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{6,14}$");

    private PhoneNumbers() {}

    /** 规范成 E.164；不合法返回 null。 */
    public static String normalize(String raw, boolean chinaSite) {
        if (raw == null) {
            return null;
        }
        String p = SEPARATORS.matcher(raw.trim()).replaceAll("");
        if (p.isEmpty() || p.length() > 20) {
            return null;
        }
        if (chinaSite) {
            String national = p.startsWith("+86") ? p.substring(3) : p.startsWith("0086") ? p.substring(4) : p;
            if (national.startsWith("86") && national.length() == 13) {
                national = national.substring(2);
            }
            return CN_NATIONAL.matcher(national).matches() ? "+86" + national : null;
        }
        return E164.matcher(p).matches() ? p : null;
    }

    /** 是否测试账号专用号段（E.164，cn-#157）：没有真实机主，不发短信、不能用短信登录或找回密码。 */
    public static boolean isTestNumber(String e164) {
        return e164 != null && CN_TEST.matcher(e164).matches();
    }

    /** 掩码：中国大陆号码 {@code 138****8000}，其他号码只留最后 4 位。 */
    public static String mask(String e164) {
        if (e164 == null || e164.length() < 8) {
            return "***";
        }
        if (e164.startsWith("+86") && e164.length() == 14) {
            return e164.substring(3, 6) + "****" + e164.substring(10);
        }
        return "***" + e164.substring(e164.length() - 4);
    }
}
