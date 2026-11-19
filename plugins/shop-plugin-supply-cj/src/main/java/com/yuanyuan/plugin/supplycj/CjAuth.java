package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.TokenCache;
import java.time.Duration;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 鉴权：API Key（凭证 {@code apiKey}）经 {@code authentication/getAccessToken} 换 access token，存 {@code ctx.tokens()}（平台按「包 / 连接」隔离）。
 * 过期时间取响应的 {@code accessTokenExpiryDate}，提前 1 天视为过期。收到鉴权类错误码时由 {@link CjHttp} 清令牌重试一次，仍失败抛 AUTH_FAILED。
 *
 * <p>不调 {@code logout}（会同时作废 access 与 refresh token，影响别的副本）；refresh token 不持久化：CJ 24 小时内重复换取返回同一个 token，进程重启后
 * 重新换取即可（wave4 总结论 6）。
 */
final class CjAuth {

    static final String TOKEN_KEY = "access-token";
    static final Duration EARLY = Duration.ofDays(1);

    String token(CjHttp.Session s) {
        CallContext ctx = s.ctx;
        String apiKey = ctx.credentials().require("apiKey");
        return ctx.tokens().get(TOKEN_KEY, () -> fetch(s, apiKey));
    }

    void invalidate(CallContext ctx) {
        ctx.tokens().invalidate(TOKEN_KEY);
    }

    private TokenCache.Token fetch(CjHttp.Session s, String apiKey) {
        ObjectNode body = CjCodec.object().put("apiKey", apiKey);
        CjHttp.CjResponse r = s.postWithoutToken("getAccessToken", "authentication/getAccessToken", body);
        if (!r.ok()) {
            if (CjErrors.isAuth(r.http(), r.code())) {
                throw SpiException.authFailed("cj getAccessToken rejected: code " + r.code());
            }
            throw r.error("getAccessToken", false);
        }
        JsonNode d = r.data();
        String token = CjCodec.text(d, "accessToken");
        if (token == null) {
            throw SpiException.retryable("cj getAccessToken returned no token");
        }
        Instant now = Instant.now(s.ctx.clock());
        Instant expiry = CjCodec.instant(CjCodec.text(d, "accessTokenExpiryDate"));
        Instant until = expiry == null ? now.plus(Duration.ofHours(1)) : expiry.minus(EARLY);
        if (!until.isAfter(now)) {
            until = now.plus(Duration.ofMinutes(5));
        }
        return new TokenCache.Token(token, until);
    }
}
