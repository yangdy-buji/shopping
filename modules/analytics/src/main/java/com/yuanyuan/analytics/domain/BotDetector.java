package com.yuanyuan.analytics.domain;

import java.util.List;
import java.util.Locale;

/**
 * 短链点击的机器人与设备大类判定（纯函数，按 User-Agent；引流页「机器人与链接预览爬虫」）：已知爬虫、链接预览抓取器与命令行工具计入
 * bot_clicks，不计入 clicks；设备大类粗分 MOBILE / TABLET / DESKTOP / UNKNOWN。只用于分类，不保存 UA。
 */
public final class BotDetector {

    public static final String MOBILE = "MOBILE";
    public static final String TABLET = "TABLET";
    public static final String DESKTOP = "DESKTOP";
    public static final String UNKNOWN = "UNKNOWN";

    private static final List<String> BOT_MARKERS = List.of(
            "bot",
            "crawler",
            "spider",
            "slurp",
            "facebookexternalhit",
            "facebookcatalog",
            "meta-externalagent",
            "pinterest",
            "twitterbot",
            "slackbot",
            "slack-imgproxy",
            "discordbot",
            "telegrambot",
            "whatsapp",
            "linkedinbot",
            "skypeuripreview",
            "embedly",
            "quora link preview",
            "redditbot",
            "applebot",
            "bingpreview",
            "headlesschrome",
            "lighthouse",
            "curl/",
            "wget/",
            "python-requests",
            "python-urllib",
            "go-http-client",
            "java/",
            "okhttp",
            "httpclient",
            "axios/",
            "node-fetch",
            "postmanruntime");

    private BotDetector() {}

    /** 空 UA 也视为机器人（浏览器都会带 UA）。 */
    public static boolean isBot(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return true;
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        for (String m : BOT_MARKERS) {
            if (ua.contains(m)) {
                return true;
            }
        }
        return false;
    }

    public static String deviceClass(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return UNKNOWN;
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        if (ua.contains("ipad")
                || ua.contains("tablet")
                || ua.contains("kindle")
                || ua.contains("silk/")
                || (ua.contains("android") && !ua.contains("mobile"))) {
            return TABLET;
        }
        if (ua.contains("mobi") || ua.contains("iphone") || ua.contains("ipod") || ua.contains("android")) {
            return MOBILE;
        }
        if (ua.contains("windows")
                || ua.contains("macintosh")
                || ua.contains("x11")
                || ua.contains("cros")
                || ua.contains("linux")) {
            return DESKTOP;
        }
        return UNKNOWN;
    }
}
