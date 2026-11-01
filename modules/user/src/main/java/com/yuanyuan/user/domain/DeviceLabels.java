package com.yuanyuan.user.domain;

/** 从 User-Agent 提取“浏览器 on 系统”，只用于会话列表与新设备提醒（不存完整 UA）。 */
public final class DeviceLabels {

    private DeviceLabels() {}

    public static String from(String ua) {
        if (ua == null || ua.isBlank()) {
            return "Unknown device";
        }
        String browser = ua.contains("Edg/")
                ? "Edge"
                : ua.contains("Firefox/")
                        ? "Firefox"
                        : ua.contains("Chrome/") ? "Chrome" : ua.contains("Safari/") ? "Safari" : "Browser";
        String os = ua.contains("iPhone") || ua.contains("iPad")
                ? "iOS"
                : ua.contains("Android")
                        ? "Android"
                        : ua.contains("Mac OS X")
                                ? "macOS"
                                : ua.contains("Windows") ? "Windows" : ua.contains("Linux") ? "Linux" : "Unknown OS";
        return browser + " on " + os;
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
