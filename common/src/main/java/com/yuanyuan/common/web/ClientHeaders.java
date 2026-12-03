package com.yuanyuan.common.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 客户端请求头与请求头会话（中国站设计 §5.9 第 3、4 条，变更 cn-#28）。
 *
 * <p>{@code X-Client-Type}：{@code miniprogram}、{@code app} 是原生客户端，其余（缺省、{@code web}、{@code h5}、不认识的值）一律按浏览器处理；
 * {@code h5} 是手机浏览器（买家站按设备带上，cn-#44），支付宝据此走手机网站支付，其余与 {@code web} 相同。
 * {@code X-App-Version}：数字点分版本（最多四段），格式不对视为没带。
 *
 * <p>请求头会话：买家接口上原生客户端不带买家会话 Cookie 时，会话 ID 从 {@code X-Session-Token} 读写，并跳过双提交 CSRF。
 * 会话解析（app {@code SessionConfiguration}）与 CSRF（{@code CsrfFilter}）用同一个判定 {@link #headerSession}，不能各写一套。
 * 跳过 CSRF 的依据：浏览器跨站请求带自定义头要先过 CORS 预检，平台不开 CORS，预检失败；而带 Cookie 的请求照常校验。
 */
public final class ClientHeaders {

    public static final String CLIENT_TYPE = "X-Client-Type";
    public static final String APP_VERSION = "X-App-Version";
    public static final String SESSION_TOKEN = "X-Session-Token";
    public static final String DEVICE_ID = "X-Device-Id";

    /** 买家会话 Cookie（与 app SessionConfiguration 一致）。 */
    public static final String BUYER_SESSION_COOKIE = "SHOP_SID";

    public static final String WEB = "web";
    public static final String MINIPROGRAM = "miniprogram";
    public static final String APP = "app";
    public static final String H5 = "h5";

    private static final String BUYER_PREFIX = "/api/buyer/";
    private static final Pattern VERSION = Pattern.compile("^\\d{1,6}(\\.\\d{1,6}){0,3}$");
    private static final Pattern DEVICE = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    private ClientHeaders() {}

    /** {@code miniprogram} / {@code app} / {@code h5} / {@code web}。 */
    public static String clientType(HttpServletRequest request) {
        String v = request.getHeader(CLIENT_TYPE);
        if (v == null) {
            return WEB;
        }
        String t = v.strip().toLowerCase(Locale.ROOT);
        return MINIPROGRAM.equals(t) || APP.equals(t) || H5.equals(t) ? t : WEB;
    }

    /** 小程序与 App；手机浏览器（h5）不是。 */
    public static boolean nativeClient(HttpServletRequest request) {
        String t = clientType(request);
        return MINIPROGRAM.equals(t) || APP.equals(t);
    }

    /** 合法的版本号，否则 null。 */
    public static String appVersion(HttpServletRequest request) {
        String v = request.getHeader(APP_VERSION);
        if (v == null) {
            return null;
        }
        String t = v.strip();
        return VERSION.matcher(t).matches() ? t : null;
    }

    /** 原生客户端带的设备 id（{@code X-Device-Id}，16–64 位字母数字横线下划线），浏览器或格式不对为 null。 */
    public static String deviceId(HttpServletRequest request) {
        if (!nativeClient(request)) {
            return null;
        }
        String v = request.getHeader(DEVICE_ID);
        return v != null && DEVICE.matcher(v.strip()).matches() ? v.strip() : null;
    }

    /**
     * 本请求的买家会话是否走请求头：站点开关打开、买家接口、原生客户端、且没带买家会话 Cookie（有 Cookie 用 Cookie）。
     * 成立时 CSRF 不校验，所以路径带 {@code .} / {@code ..} 段（规范化不处理，可能被路由到别的区域）一律不成立。
     */
    public static boolean headerSession(HttpServletRequest request, boolean enabled) {
        if (!enabled) {
            return false;
        }
        String path = RequestPaths.of(request);
        return path.startsWith(BUYER_PREFIX)
                && !hasDotSegment(path)
                && nativeClient(request)
                && !hasCookie(request, BUYER_SESSION_COOKIE);
    }

    static boolean hasDotSegment(String path) {
        for (String seg : path.split("/", -1)) {
            if (seg.equals(".") || seg.equals("..")) {
                return true;
            }
        }
        return false;
    }

    /** 数字逐段比较（缺的段按 0），{@code a < b} 返回负数。 */
    public static int compareVersions(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? Long.parseLong(x[i]) : 0;
            long q = i < y.length ? Long.parseLong(y[i]) : 0;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    private static boolean hasCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return false;
        }
        for (Cookie c : cookies) {
            if (name.equals(c.getName())
                    && c.getValue() != null
                    && !c.getValue().isBlank()) {
                return true;
            }
        }
        return false;
    }
}
