package com.yuanyuan.web.hook;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 三个 webhook 入口共用的请求转换：请求头名统一小写（各渠道验签按小写名取签名头，HTTP 头名大小写不敏感），
 * 缺省请求体按空字节交给渠道验签（验签失败由渠道返回 400，不在这里另判）。
 */
public final class WebhookRequests {

    private static final byte[] EMPTY = new byte[0];

    private WebhookRequests() {}

    public static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            h.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return h;
    }

    public static byte[] body(byte[] body) {
        return body == null ? EMPTY : body;
    }
}
