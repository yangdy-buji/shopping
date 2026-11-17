package com.yuanyuan.web.buyer.analytics;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;

/**
 * 匿名访客 id（平台 SPI 计划 K1，待定 K1-2 方案 A）：买家站 proxy 下发的第一方 Cookie {@code yy_aid}（HttpOnly、SameSite=Lax、30 天、随机 Base64URL），
 * 只用于来源归因，不含个人信息。这里只读取、校验格式；格式不对视为没有。
 */
public final class AnonymousVisitor {

    public static final String COOKIE = "yy_aid";
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9_-]{16,40}$");

    private AnonymousVisitor() {}

    public static boolean valid(String id) {
        return id != null && FORMAT.matcher(id).matches();
    }

    /** 请求 Cookie 中的匿名访客 id；没有或格式不对为 null。 */
    public static String of(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (COOKIE.equals(c.getName()) && valid(c.getValue())) {
                return c.getValue();
            }
        }
        return null;
    }
}
