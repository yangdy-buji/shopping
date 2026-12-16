package com.yuanyuan.user.domain;

import com.yuanyuan.common.site.SiteContext;

/** 从 User-Agent 提取“浏览器 on 系统”，只用于会话列表与新设备提醒（不存完整 UA）。 */
public final class DeviceLabels {

    private DeviceLabels() {}

    public static String from(String ua) {
        return from(ua, SiteContext.chinaSite());
    }

    /** 按站点语言（中国站 “Chrome（macOS）”，cn-#76）；标签在登录时写入会话，不随后续改动变化。 */
    static String from(String ua, boolean cn) {
        if (ua == null || ua.isBlank()) {
            return cn ? "未知设备" : "Unknown device";
        }
        String browser = ua.contains("Edg/")
                ? "Edge"
                : ua.contains("Firefox/")
                        ? "Firefox"
                        : ua.contains("Chrome/")
                                ? "Chrome"
                                : ua.contains("Safari/") ? "Safari" : cn ? "浏览器" : "Browser";
        String os = ua.contains("iPhone") || ua.contains("iPad")
                ? "iOS"
                : ua.contains("Android")
                        ? "Android"
                        : ua.contains("Mac OS X")
                                ? "macOS"
                                : ua.contains("Windows")
                                        ? "Windows"
                                        : ua.contains("Linux") ? "Linux" : cn ? "未知系统" : "Unknown OS";
        return cn ? browser + "（" + os + "）" : browser + " on " + os;
    }

    /** 一期以 IP 前缀近似“地区”（IPv4 取前三段，IPv6 取前四组），不做地理库查询。 */
    public static String ipRegion(String ip) {
        if (ip == null || ip.isBlank()) {
            return null;
        }
        if (ip.contains(":")) {
            String[] p = ip.split(":");
            return String.join(":", java.util.Arrays.copyOf(p, Math.min(4, p.length))) + "::/64";
        }
        int last = ip.lastIndexOf('.');
        return last > 0 ? ip.substring(0, last) + ".0/24" : ip;
    }
}
