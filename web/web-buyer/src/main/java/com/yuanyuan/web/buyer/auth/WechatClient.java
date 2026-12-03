package com.yuanyuan.web.buyer.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 微信服务端接口（中国站设计 §5.9 第 2 条，变更 cn-#28）：小程序 {@code jscode2session}、网页与 App 授权 {@code sns/oauth2/access_token}、
 * 小程序手机号 {@code wxa/business/getuserphonenumber}（接口调用凭据用 {@code cgi-bin/stable_token}，多实例互不作废）。
 *
 * <p>微信出错时 HTTP 仍是 200、正文带 {@code errcode}；{@code jscode2session} 的 Content-Type 是 text/plain，所以一律按字符串读再解析。查询串已自行编码，用 {@link URI} 传入避免二次编码。
 * {@code session_key} 与网页授权的 {@code access_token} 不保存、不记日志、不往外返回。日志只记 errcode。
 */
public class WechatClient {

    /** 换码得到的身份；unionid 在未绑定开放平台时为空。 */
    public record Identity(String openid, String unionid) {
        @Override
        public String toString() {
            return "Identity[openid=***, unionid=" + (unionid == null ? "null" : "***") + "]";
        }
    }

    /** 微信返回了 errcode（或正文无法解析，errcode 为 -2）。 */
    public static class WechatException extends RuntimeException {
        private final int errcode;

        public WechatException(int errcode) {
            super("wechat errcode=" + errcode);
            this.errcode = errcode;
        }

        public int errcode() {
            return errcode;
        }
    }

    private record Token(String value, Instant expiresAt) {}

    private final RestClient http;
    private final JsonMapper json;
    private final String apiBase;
    private final Clock clock;
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();

    public WechatClient(RestClient http, JsonMapper json, String apiBase, Clock clock) {
        this.http = http;
        this.json = json;
        this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        this.clock = clock;
    }

    /** 小程序 wx.login 的 code。 */
    public Identity code2Session(String appId, String secret, String code) {
        JsonNode n = get("/sns/jscode2session?appid=" + enc(appId) + "&secret=" + enc(secret) + "&js_code=" + enc(code)
                + "&grant_type=authorization_code");
        return identity(n);
    }

    /** 公众号网页授权、App 微信登录的 code。 */
    public Identity oauth(String appId, String secret, String code) {
        JsonNode n = get("/sns/oauth2/access_token?appid=" + enc(appId) + "&secret=" + enc(secret) + "&code="
                + enc(code) + "&grant_type=authorization_code");
        return identity(n);
    }

    /**
     * 小程序“手机号快速验证”组件的 code 换手机号；只收中国大陆号码（countryCode 86），返回 11 位号码，其余返回 null。
     * 凭据失效（40001、42001）时刷新一次重试。
     */
    public String phoneNumber(String appId, String secret, String phoneCode) {
        for (int attempt = 0; ; attempt++) {
            String token = accessToken(appId, secret);
            try {
                JsonNode n = post(
                        "/wxa/business/getuserphonenumber?access_token=" + enc(token),
                        json.writeValueAsString(Map.of("code", phoneCode)));
                JsonNode info = n.path("phone_info");
                if (!"86".equals(info.path("countryCode").asString(""))) {
                    return null;
                }
                String pure = info.path("purePhoneNumber").asString("");
                return pure.isEmpty() ? null : pure;
            } catch (WechatException e) {
                if (attempt == 0 && (e.errcode() == 40001 || e.errcode() == 42001)) {
                    tokens.remove(appId);
                    continue;
                }
                throw e;
            }
        }
    }

    String accessToken(String appId, String secret) {
        Token t = tokens.get(appId);
        Instant now = clock.instant();
        if (t != null && t.expiresAt().isAfter(now)) {
            return t.value();
        }
        JsonNode n = post(
                "/cgi-bin/stable_token",
                json.writeValueAsString(Map.of(
                        "grant_type", "client_credential", "appid", appId, "secret", secret, "force_refresh", false)));
        String value = n.path("access_token").asString("");
        if (value.isEmpty()) {
            throw new WechatException(-2);
        }
        // 提前 5 分钟换新（stable_token 有效期 7200 秒）
        long ttl = Math.max(60, n.path("expires_in").asLong(7200) - 300);
        tokens.put(appId, new Token(value, now.plusSeconds(ttl)));
        return value;
    }

    private Identity identity(JsonNode n) {
        String openid = n.path("openid").asString("");
        if (openid.isEmpty()) {
            throw new WechatException(-2);
        }
        String unionid = n.path("unionid").asString("");
        return new Identity(openid, unionid.isEmpty() ? null : unionid);
    }

    private JsonNode get(String pathAndQuery) {
        return parse(
                http.get().uri(URI.create(apiBase + pathAndQuery)).retrieve().body(String.class));
    }

    private JsonNode post(String pathAndQuery, String body) {
        return parse(http.post()
                .uri(URI.create(apiBase + pathAndQuery))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class));
    }

    private JsonNode parse(String body) {
        JsonNode n;
        try {
            n = json.readTree(body == null ? "" : body);
        } catch (RuntimeException e) {
            throw new WechatException(-2);
        }
        int errcode = n.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new WechatException(errcode);
        }
        return n;
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }
}
