package com.yuanyuan.web.admin.auth;

import static com.yuanyuan.web.admin.auth.PassportOidc.DISCOVERY_TTL;
import static com.yuanyuan.web.admin.auth.PassportOidc.JWKS_TTL;
import static com.yuanyuan.web.admin.auth.PassportOidc.PASSPORT_UNAVAILABLE;
import static com.yuanyuan.web.admin.auth.PassportOidc.TIMEOUT;
import static com.yuanyuan.web.admin.auth.PassportOidc.TOKEN_INVALID;
import static com.yuanyuan.web.admin.auth.PassportOidc.stripSlash;
import static com.yuanyuan.web.admin.auth.PassportOidc.text;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.web.admin.auth.PassportOidc.Endpoints;
import com.yuanyuan.web.admin.auth.PassportOidc.LoginFailure;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passport 的发现文档与 JWKS 缓存、HTTP 收发与 JSON 解析（从 {@link PassportOidc} 拆出，iteration-5 #896）。
 *
 * <p>三项缓存（发现文档、JWKS 源与其 URI）与 JWKS 的双检锁同在本类，只有 PassportOidc 构造时建的一个实例；RestClient 由 PassportOidc 建好传入并共用。
 */
final class PassportTransport {

    private final PassportProperties props;
    private final Clock clock;
    private final JsonMapper json;
    private final RestClient http;
    private volatile Discovered discovered;
    private volatile JWKSource<SecurityContext> keys;
    private volatile String keysUri;

    PassportTransport(PassportProperties props, Clock clock, JsonMapper json, RestClient http) {
        this.props = props;
        this.clock = clock;
        this.json = json;
        this.http = http;
    }

    /** 最近一次成功的发现结果（可能为空）。 */
    Discovered discovered() {
        return discovered;
    }

    record Discovered(Endpoints endpoints, Instant fetchedAt) {}

    record Response(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    /** 发现文档缓存 1 小时；过期后刷新失败时继续用旧的。 */
    Endpoints endpoints() throws LoginFailure {
        Discovered d = discovered;
        Instant now = clock.instant();
        if (d != null && now.isBefore(d.fetchedAt().plus(DISCOVERY_TTL))) {
            return d.endpoints();
        }
        try {
            Endpoints fresh = discover();
            discovered = new Discovered(fresh, now);
            return fresh;
        } catch (LoginFailure e) {
            if (d != null) {
                return d.endpoints();
            }
            throw e;
        }
    }

    private Endpoints discover() throws LoginFailure {
        String issuer = props.issuer();
        if (issuer == null || issuer.isBlank()) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "issuer not configured");
        }
        Response r = send(() -> http.get()
                .uri(URI.create(stripSlash(issuer) + "/.well-known/openid-configuration"))
                .accept(MediaType.APPLICATION_JSON));
        if (!r.ok()) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "discovery " + r.status());
        }
        JsonNode doc;
        try {
            doc = json.readTree(r.body());
        } catch (RuntimeException e) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "discovery malformed");
        }
        // OpenID Connect Discovery §4.3：发现文档里的 issuer 必须与配置一致
        if (!issuer.equals(text(doc, "issuer"))) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "discovery issuer mismatch");
        }
        Endpoints ep = new Endpoints(
                text(doc, "authorization_endpoint"),
                text(doc, "token_endpoint"),
                text(doc, "userinfo_endpoint"),
                text(doc, "jwks_uri"),
                text(doc, "end_session_endpoint"));
        if (ep.authorization() == null || ep.token() == null || ep.userinfo() == null || ep.jwks() == null) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "discovery incomplete");
        }
        return ep;
    }

    JWKSource<SecurityContext> keys(String uri) throws LoginFailure {
        JWKSource<SecurityContext> k = keys;
        if (k != null && uri.equals(keysUri)) {
            return k;
        }
        synchronized (this) {
            if (keys == null || !uri.equals(keysUri)) {
                try {
                    keys = JWKSourceBuilder.<SecurityContext>create(
                                    URI.create(uri).toURL(),
                                    new DefaultResourceRetriever(
                                            (int) TIMEOUT.toMillis(), (int) TIMEOUT.toMillis(), 256 * 1024))
                            .cache(JWKS_TTL.toMillis(), TIMEOUT.toMillis())
                            .refreshAheadCache(false)
                            .retrying(false)
                            .build();
                    keysUri = uri;
                } catch (Exception e) {
                    throw new LoginFailure(PASSPORT_UNAVAILABLE, "jwks uri invalid");
                }
            }
            return keys;
        }
    }

    interface Call {
        RestClient.RequestHeadersSpec<?> spec();
    }

    /** 网络错误（连不上、超时）按 Passport 不可用。 */
    Response send(Call call) throws LoginFailure {
        try {
            return call.spec()
                    .exchange((req, res) -> new Response(
                            res.getStatusCode().value(),
                            new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw new LoginFailure(
                    PASSPORT_UNAVAILABLE,
                    "passport unreachable: " + e.getClass().getSimpleName());
        }
    }

    JsonNode readJson(String body) throws LoginFailure {
        try {
            return json.readTree(body);
        } catch (RuntimeException e) {
            throw new LoginFailure(TOKEN_INVALID, "response is not json");
        }
    }
}
