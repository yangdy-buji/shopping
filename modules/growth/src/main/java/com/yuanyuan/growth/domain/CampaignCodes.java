package com.yuanyuan.growth.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/** 活动编码（utm_campaign）：{@code [a-z0-9_]{3,40}}，推荐 {@code <季节或节日><年>_<品类>}，如 {@code bf2026_kitchen}（待定 G2-3）。 */
public final class CampaignCodes {

    private static final Pattern CODE = Pattern.compile("[a-z0-9_]{3,40}");

    private CampaignCodes() {}

    /** 规整（去空白、转小写）后校验；不合法返回 null。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip().toLowerCase(Locale.ROOT);
        return CODE.matcher(s).matches() ? s : null;
    }
}
