package com.yuanyuan.web.b2b;

import com.yuanyuan.common.web.IpLiterals;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 站点买家的来源 IP（设计 22-B2B 贸易站 §8）：请求经站点的 Pages Function 转发，直连 IP 是 Cloudflare 的，真实 IP 在
 * {@code X-Edge-Client-IP}，只有边缘密钥正确（{@link EdgeKeyFilter} 已核对）时才可信。本模块一律用这里取 IP，不直接用 getRemoteAddr()。
 */
public final class EdgeClient {

    static final String HEADER = "X-Edge-Client-IP";

    /** 由 {@link EdgeKeyFilter} 写入；请求属性客户端无法伪造。 */
    private static final String TRUSTED_ATTR = EdgeClient.class.getName() + ".trusted";

    private EdgeClient() {}

    static void trust(HttpServletRequest request) {
        request.setAttribute(TRUSTED_ATTR, Boolean.TRUE);
    }

    /** 密钥正确且头里恰好是一个合法 IP 时取它，否则为直连 IP（已经 TrustedProxyFilter 解析）。 */
    public static String ip(HttpServletRequest request) {
        return trustedIp(request).orElseGet(request::getRemoteAddr);
    }

    /** 只认边缘转来的买家 IP；没有为空——直连 IP 是 Cloudflare 的，很多买家共用，不能拿来当某个人计数。 */
    static Optional<String> trustedIp(HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute(TRUSTED_ATTR))) {
            return Optional.empty();
        }
        List<String> values = Collections.list(request.getHeaders(HEADER));
        return values.size() == 1 ? IpLiterals.canonical(values.getFirst()) : Optional.empty();
    }
}
