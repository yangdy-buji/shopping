package com.yuanyuan.growth.domain;

import com.yuanyuan.growth.api.Platform;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 变体的链接（引流页「来源归因 → 链接规范」）：utm_source = 平台小写、utm_medium = social、utm_campaign = 活动编码、
 * utm_content = {@code pv_<变体 id 的 base36>}。每个变体一个短链；Pinterest 的帖子链接直接用商品页 + 同一组 UTM（对跳转敏感），
 * Instagram、TikTok 正文不放链接（走 bio，G4），其余平台帖子里放短链。
 */
public final class VariantLinks {

    public static final String MEDIUM = "social";

    /** 没有活动时的 utm_campaign。 */
    public static final String NO_CAMPAIGN = "organic";

    private VariantLinks() {}

    public static String utmContent(long variantId) {
        return "pv_" + Long.toString(variantId, 36);
    }

    /** 落地页 + UTM（落地页已有查询串时用 & 连接）。 */
    public static String withUtm(String landingUrl, Platform platform, String campaignCode, long variantId) {
        String sep = landingUrl.contains("?") ? "&" : "?";
        return landingUrl + sep + "utm_source=" + platform.utmSource() + "&utm_medium=" + MEDIUM + "&utm_campaign="
                + URLEncoder.encode(campaignCode, StandardCharsets.UTF_8) + "&utm_content=" + utmContent(variantId);
    }

    /**
     * 帖子里放的链接：Pinterest 为落地页 + UTM；Instagram、TikTok 为空（走 bio）；Facebook、X 为短链。
     */
    public static String postLink(Platform platform, String landingWithUtm, String shortUrl) {
        return switch (platform) {
            case PINTEREST -> landingWithUtm;
            case INSTAGRAM, TIKTOK -> null;
            case FACEBOOK, X -> shortUrl;
        };
    }
}
