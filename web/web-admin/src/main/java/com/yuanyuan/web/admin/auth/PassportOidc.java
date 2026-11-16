package com.yuanyuan.web.admin.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.PassportProperties;
import java.io.Serializable;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 员工登录的 Passport OIDC 依赖方（变更 5-#785，规格 §7.2，计划 Global Constraints）：授权地址、授权码换令牌、ID Token 校验、
 * userinfo、退出地址。端点从发现文档 {@code {issuer}/.well-known/openid-configuration} 读取（首次使用时取、缓存 1 小时，
 * 构造时不发请求：LOCAL 模式与启动都不需要 Passport 可达）。
 *
 * <p>ID Token 校验：
 *
 * <ul>
 *   <li>签名 RS256，JWKS 缓存 10 分钟，遇到未知 {@code kid} 刷新一次（Nimbus 缓存源内置，刷新限速 30 秒）；
 *   <li>{@code iss} 等于配置的 issuer、{@code aud} 含 client-id（多个受众时 {@code azp} 须为本客户端）、{@code exp}（允许 60 秒偏差）、
 *       {@code nonce}；
 *   <li>{@code acr == urn:passport:acr:mfa}，否则 {@code mfa_required}；
 *   <li>{@code now - auth_time <= 12h}（用注入的 Clock），缺失或在未来超过 60 秒按 {@code token_invalid}；
 *   <li>必须带 {@code authz} 且 {@code app} 为本应用、{@code scope == platform}，否则 {@code not_member}。
 * </ul>
 *
 * Passport 的 ID Token 不带 email、name（只在 userinfo 中），所以换令牌后再用 access_token 调 userinfo，并要求其 {@code sub} 与 ID
 * Token 一致。令牌端点用 client_secret_basic（client_id、client_secret 先 form 编码再 Basic，RFC 6749 §2.3.1），密钥不进请求体、
 * 不进日志。
 */
@Component
public class PassportOidc {

    static final String SCOPE = "openid profile email permissions";
    static final long MAX_AGE_SECONDS = 43_200;
    static final String ACR_MFA = "urn:passport:acr:mfa";
    static final String AUTHZ_SCOPE = "platform";
    static final Duration JWKS_TTL = Duration.ofMinutes(10);
    static final Duration DISCOVERY_TTL = Duration.ofHours(1);
    static final Duration TIMEOUT = Duration.ofSeconds(5);
    static final long CLOCK_SKEW_SECONDS = 60;
    static final String CALLBACK_PATH = "/api/admin/v1/auth/passport/callback";

    /** 安全事件令牌的 JWT 头 {@code typ}（RFC 8417 §2.3）；ID Token 的 {@code JWT} 或缺省在事件路径上一律拒绝。 */
    static final JOSEObjectType SET_TYPE = new JOSEObjectType("secevent+jwt");

    /** 事件 {@code iat} 与当前时间允许相差的秒数（计划 Global Constraints）。 */
    static final long SET_IAT_WINDOW_SECONDS = 300;

    /** 站内回跳路径（计划 Task 3）；另拒绝反斜杠与控制字符：浏览器把 {@code /\evil} 当作 {@code //evil}。 */
    private static final Pattern SAFE_RETURN = Pattern.compile("^/(?!/)[^\\s]*$");

    /** 登录失败的 {@code /login?error=} 取值（计划 Task 3，原样使用）。 */
    public static final String STATE_INVALID = "state_invalid";

    public static final String TOKEN_INVALID = "token_invalid";
    public static final String MFA_REQUIRED = "mfa_required";
    public static final String NOT_MEMBER = "not_member";
    public static final String ACCOUNT_DISABLED = "account_disabled";
    public static final String PASSPORT_UNAVAILABLE = "passport_unavailable";
    /** 登录过程中收到了该员工的安全事件（停用或权限变化），刚建的会话已作废，重新登录即可（计划 Task 5）。 */
    public static final String SESSION_REVOKED = "session_revoked";

    /**
     * 授权请求的临时状态，存 Redis（{@link PassportStateStore}），回调时核对。
     *
     * @param browserHash 发起登录的浏览器绑定值（回调路径上的 HttpOnly Cookie）的 SHA-256：回调时 Cookie 须与之相同，防登录 CSRF 与
     *     授权码注入（别的浏览器拿到 state 也用不了）
     */
    public record Pending(String state, String nonce, String codeVerifier, String returnTo, String browserHash)
            implements Serializable {}

    /**
     * 校验通过的登录。
     *
     * @param permissions {@code authz.permissions}，可含 {@code *}
     * @param authTime 首个因子完成的时间（{@code auth_time}）
     * @param idToken 原始 ID Token，退出时作 {@code id_token_hint}
     * @param roles {@code authz.roles}，只用于记角色指纹基线（变更 5-#785）；缺失时为 null
     */
    public record Verified(
            String subject,
            String email,
            String name,
            List<String> permissions,
            Instant authTime,
            String acr,
            List<String> amr,
            String idToken,
            List<String> roles) {}

    /** 登录失败，{@link #code()} 为 {@code /login?error=} 的取值；message 只含原因类别，不含令牌与个人信息。 */
    public static final class LoginFailure extends Exception {
        private final String code;

        LoginFailure(String code, String reason) {
            super(reason);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /**
     * 校验通过的安全事件（Passport SET，app-rbac §5.3）。
     *
     * @param type 事件类型（{@code events} 唯一键去掉 {@code <issuer>/events/} 前缀，如 {@code member-changed}）
     * @param externalId 可为 null（Passport 尚未收到回写）
     */
    public record SecurityEvent(
            String jti,
            String subject,
            String type,
            String app,
            String scope,
            String status,
            boolean accountEnabled,
            String externalId) {}

    /**
     * 安全事件不合格。{@link #isTransient()} 为真时是 Passport（发现文档、JWKS）暂不可达，应让 Passport 重试；否则是令牌本身无效。
     * message 只含原因类别。
     */
    public static final class EventRejected extends Exception {
        private final boolean transientFailure;

        EventRejected(boolean transientFailure, String reason) {
            super(reason);
            this.transientFailure = transientFailure;
        }

        public boolean isTransient() {
            return transientFailure;
        }
    }

    record Endpoints(String authorization, String token, String userinfo, String jwks, String endSession) {}

    private record Discovered(Endpoints endpoints, Instant fetchedAt) {}

    private record Response(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final PassportProperties props;
    private final String adminBaseUrl;
    private final Clock clock;
    private final JsonMapper json;
    private final RestClient http;
    private volatile Discovered discovered;
    private volatile JWKSource<SecurityContext> keys;
    private volatile String keysUri;

    PassportOidc(
            PassportProperties props,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl,
            Clock clock,
            JsonMapper json) {
        this.props = props;
        this.adminBaseUrl = stripSlash(adminBaseUrl);
        this.clock = clock;
        this.json = json;
        HttpClient jdk = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(TIMEOUT);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    // ---------- 授权请求 ----------

    /** @param browserBinding 写进浏览器 Cookie 的随机值（这里只存其哈希） */
    public Pending newPending(String returnTo, String browserBinding) {
        return new Pending(
                Hashes.randomToken(),
                Hashes.randomToken(),
                Hashes.randomToken(48),
                safeReturn(returnTo),
                Hashes.sha256Hex(browserBinding));
    }

    /** 302 目标：Passport 授权端点（读发现文档，Passport 不可达时抛 {@code passport_unavailable}）。 */
    public String authorizationUrl(Pending pending) throws LoginFailure {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("response_type", "code");
        q.put("client_id", props.clientId());
        q.put("redirect_uri", redirectUri());
        q.put("scope", SCOPE);
        q.put("state", pending.state());
        q.put("nonce", pending.nonce());
        q.put("code_challenge", s256(pending.codeVerifier()));
        q.put("code_challenge_method", "S256");
        q.put("max_age", String.valueOf(MAX_AGE_SECONDS));
        return endpoints().authorization() + "?" + query(q);
    }

    // ---------- 回调 ----------

    /** 授权码换令牌、校验 ID Token、取 userinfo。 */
    public Verified complete(Pending pending, String code) throws LoginFailure {
        Endpoints ep = endpoints();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", redirectUri());
        form.put("code_verifier", pending.codeVerifier());
        Response token = send(() -> http.post()
                .uri(URI.create(ep.token()))
                .headers(h -> h.setBasicAuth(formEncode(props.clientId()), formEncode(props.clientSecret())))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(query(form)));
        if (!token.ok()) {
            throw new LoginFailure(
                    token.status() >= 500 ? PASSPORT_UNAVAILABLE : TOKEN_INVALID, "token endpoint " + token.status());
        }
        JsonNode t = readJson(token.body());
        String idToken = text(t, "id_token");
        String accessToken = text(t, "access_token");
        if (idToken == null || accessToken == null) {
            throw new LoginFailure(TOKEN_INVALID, "token response without id_token or access_token");
        }
        JWTClaimsSet claims = verify(idToken, pending.nonce(), ep);
        String subject = claims.getSubject();
        String acr = string(claims, "acr");
        if (!ACR_MFA.equals(acr)) {
            throw new LoginFailure(MFA_REQUIRED, "acr is not mfa");
        }
        Instant authTime = authTime(claims);
        List<String> permissions = permissions(claims);

        Response info = send(() -> http.get()
                .uri(URI.create(ep.userinfo()))
                .headers(h -> h.setBearerAuth(accessToken))
                .accept(MediaType.APPLICATION_JSON));
        if (!info.ok()) {
            throw new LoginFailure(
                    info.status() >= 500 ? PASSPORT_UNAVAILABLE : TOKEN_INVALID, "userinfo " + info.status());
        }
        JsonNode u = readJson(info.body());
        if (!subject.equals(text(u, "sub"))) {
            throw new LoginFailure(TOKEN_INVALID, "userinfo subject mismatch");
        }
        // email_verified=false 的邮箱不用于关联或建影子账号（缺省视为已验证：Passport 只发账号邮箱）
        String email = emailVerifiedFalse(u) ? null : text(u, "email");
        return new Verified(
                subject,
                email,
                text(u, "name"),
                permissions,
                authTime,
                acr,
                stringList(claims, "amr"),
                idToken,
                roles(claims));
    }

    JWTClaimsSet verify(String idToken, String nonce, Endpoints ep) throws LoginFailure {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(Set.of(JWSAlgorithm.RS256), keys(ep.jwks())));
        DefaultJWTClaimsVerifier<SecurityContext> verifier = new DefaultJWTClaimsVerifier<>(
                props.clientId(),
                new JWTClaimsSet.Builder().issuer(props.issuer()).build(),
                Set.of("sub", "iat", "exp", "nonce", "auth_time"));
        verifier.setMaxClockSkew((int) CLOCK_SKEW_SECONDS);
        processor.setJWTClaimsSetVerifier(verifier);
        JWTClaimsSet claims;
        try {
            claims = processor.process(SignedJWT.parse(idToken), null);
        } catch (KeySourceException e) {
            throw new LoginFailure(PASSPORT_UNAVAILABLE, "jwks unavailable");
        } catch (ParseException | BadJOSEException | JOSEException e) {
            throw new LoginFailure(
                    TOKEN_INVALID, "id token rejected: " + e.getClass().getSimpleName());
        }
        List<String> aud = claims.getAudience();
        if (aud.size() > 1 && !props.clientId().equals(string(claims, "azp"))) {
            throw new LoginFailure(TOKEN_INVALID, "azp is not this client");
        }
        String got = string(claims, "nonce");
        if (got == null || !Hashes.constantTimeEquals(nonce, got)) {
            throw new LoginFailure(TOKEN_INVALID, "nonce mismatch");
        }
        return claims;
    }

    // ---------- 安全事件 ----------

    /**
     * 校验 Passport 推送的安全事件令牌（规格 §7.4，app-rbac §5.4）：
     *
     * <ul>
     *   <li>JWT 头 {@code typ} 必须为 {@code secevent+jwt}（不接受 ID Token 冒充事件），{@code alg} 只接受 RS256；
     *   <li>签名用与登录相同的 JWKS（缓存 10 分钟，未知 {@code kid} 刷新一次）；
     *   <li>{@code iss} 等于配置的 issuer，{@code aud}（字符串或数组）含 client-id；
     *   <li>{@code iat} 与当前时间（注入的 Clock）相差不超过 5 分钟；
     *   <li>必须带 {@code jti}、{@code sub_id}（{@code format=iss_sub}、{@code iss} 为本 issuer）与恰好一个 {@code events} 项，
     *       事件 URI 前缀为 {@code <issuer>/events/}，值含 {@code status} 与布尔 {@code accountEnabled}。
     * </ul>
     *
     * 不检查 {@code jti} 是否重复（由调用方去重）。
     */
    public SecurityEvent verifyEvent(String token) throws EventRejected {
        if (token == null || token.isBlank()) {
            throw new EventRejected(false, "empty body");
        }
        Endpoints ep;
        try {
            ep = endpoints();
        } catch (LoginFailure e) {
            throw new EventRejected(true, "discovery unavailable");
        }
        JWKSource<SecurityContext> jwks;
        try {
            jwks = keys(ep.jwks());
        } catch (LoginFailure e) {
            throw new EventRejected(true, "jwks unavailable");
        }
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(SET_TYPE));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(Set.of(JWSAlgorithm.RS256), jwks));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(
                props.clientId(),
                new JWTClaimsSet.Builder().issuer(props.issuer()).build(),
                Set.of("iat", "jti", "sub_id", "events")));
        JWTClaimsSet claims;
        try {
            claims = processor.process(SignedJWT.parse(token.strip()), null);
        } catch (KeySourceException e) {
            throw new EventRejected(true, "jwks unavailable");
        } catch (ParseException | BadJOSEException | JOSEException e) {
            throw new EventRejected(false, "set rejected: " + e.getClass().getSimpleName());
        }
        Instant iat = claims.getIssueTime().toInstant();
        if (Math.abs(Duration.between(iat, clock.instant()).toSeconds()) > SET_IAT_WINDOW_SECONDS) {
            throw new EventRejected(false, "iat outside the allowed window");
        }
        String jti = claims.getJWTID();
        if (jti.isBlank() || jti.length() > 128) {
            throw new EventRejected(false, "jti malformed");
        }
        if (!(claims.getClaim("sub_id") instanceof Map<?, ?> subId)
                || !"iss_sub".equals(subId.get("format"))
                || !props.issuer().equals(subId.get("iss"))
                || !(subId.get("sub") instanceof String sub)
                || sub.isBlank()) {
            throw new EventRejected(false, "sub_id malformed");
        }
        if (!(claims.getClaim("events") instanceof Map<?, ?> events) || events.size() != 1) {
            throw new EventRejected(false, "events must hold exactly one event");
        }
        Map.Entry<?, ?> only = events.entrySet().iterator().next();
        String prefix = stripSlash(props.issuer()) + "/events/";
        if (!(only.getKey() instanceof String uri) || !uri.startsWith(prefix) || uri.length() == prefix.length()) {
            throw new EventRejected(false, "event type malformed");
        }
        if (!(only.getValue() instanceof Map<?, ?> body)
                || !(body.get("status") instanceof String status)
                || !(body.get("accountEnabled") instanceof Boolean enabled)) {
            throw new EventRejected(false, "event payload malformed");
        }
        Object externalId = body.get("externalId");
        return new SecurityEvent(
                jti,
                sub,
                uri.substring(prefix.length()),
                body.get("app") instanceof String a ? a : null,
                body.get("scope") instanceof String sc ? sc : null,
                status,
                enabled,
                externalId instanceof String x ? x : null);
    }

    private Instant authTime(JWTClaimsSet claims) throws LoginFailure {
        Date d;
        try {
            d = claims.getDateClaim("auth_time");
        } catch (ParseException e) {
            throw new LoginFailure(TOKEN_INVALID, "auth_time malformed");
        }
        if (d == null) {
            throw new LoginFailure(TOKEN_INVALID, "auth_time missing");
        }
        Instant authTime = d.toInstant();
        Instant now = clock.instant();
        if (authTime.isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))) {
            throw new LoginFailure(TOKEN_INVALID, "auth_time in the future");
        }
        if (Duration.between(authTime, now).toSeconds() > MAX_AGE_SECONDS) {
            throw new LoginFailure(TOKEN_INVALID, "auth_time older than max_age");
        }
        return authTime;
    }

    private List<String> permissions(JWTClaimsSet claims) throws LoginFailure {
        Object raw = claims.getClaim("authz");
        if (!(raw instanceof Map<?, ?> authz)) {
            throw new LoginFailure(NOT_MEMBER, "authz missing");
        }
        if (!props.appKey().equals(authz.get("app")) || !AUTHZ_SCOPE.equals(authz.get("scope"))) {
            throw new LoginFailure(NOT_MEMBER, "authz is not for this application's platform scope");
        }
        Object perms = authz.get("permissions");
        if (perms == null) {
            return List.of();
        }
        if (!(perms instanceof List<?> list)) {
            throw new LoginFailure(TOKEN_INVALID, "authz.permissions malformed");
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object o : list) {
            if (!(o instanceof String s)) {
                throw new LoginFailure(TOKEN_INVALID, "authz.permissions malformed");
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    /** {@code authz.roles}（角色键）：只用于记角色指纹基线，不参与鉴权；缺失或格式不对时为 null（不因此拒绝登录）。 */
    private static List<String> roles(JWTClaimsSet claims) {
        if (!(claims.getClaim("authz") instanceof Map<?, ?> authz) || !(authz.get("roles") instanceof List<?> list)) {
            return null;
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object o : list) {
            if (!(o instanceof String s)) {
                return null;
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    // ---------- 退出 ----------

    /**
     * Passport 结束会话地址：{@code end_session_endpoint}（发现文档已缓存时；否则 {@code {issuer}/connect/logout}，不为退出去请求
     * Passport）带 {@code id_token_hint} 与 {@code post_logout_redirect_uri}。没有 ID Token（不是经 Passport 建立的会话）时直接返回
     * 退出后回跳地址。
     */
    public String endSessionUrl(String idToken) {
        String after = postLogoutRedirectUri();
        if (idToken == null || idToken.isBlank()) {
            return after;
        }
        Discovered d = discovered;
        String endpoint = d != null && d.endpoints().endSession() != null
                ? d.endpoints().endSession()
                : stripSlash(props.issuer()) + "/connect/logout";
        Map<String, String> q = new LinkedHashMap<>();
        q.put("id_token_hint", idToken);
        q.put("post_logout_redirect_uri", after);
        return endpoint + "?" + query(q);
    }

    // ---------- 配置与发现 ----------

    String redirectUri() {
        String v = props.redirectUri();
        return v == null || v.isBlank() ? adminBaseUrl + CALLBACK_PATH : v;
    }

    String postLogoutRedirectUri() {
        String v = props.postLogoutRedirectUri();
        return v == null || v.isBlank() ? adminBaseUrl + "/login" : v;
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

    private JWKSource<SecurityContext> keys(String uri) throws LoginFailure {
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

    // ---------- HTTP 与解析 ----------

    private interface Call {
        RestClient.RequestHeadersSpec<?> spec();
    }

    /** 网络错误（连不上、超时）按 Passport 不可用。 */
    private Response send(Call call) throws LoginFailure {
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

    private JsonNode readJson(String body) throws LoginFailure {
        try {
            return json.readTree(body);
        } catch (RuntimeException e) {
            throw new LoginFailure(TOKEN_INVALID, "response is not json");
        }
    }

    private static boolean emailVerifiedFalse(JsonNode u) {
        JsonNode v = u.get("email_verified");
        if (v == null || v.isNull()) {
            return false;
        }
        return v.isBoolean() ? !v.asBoolean() : "false".equalsIgnoreCase(v.asString());
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || !v.isString() ? null : v.asString();
    }

    private static String string(JWTClaimsSet claims, String name) throws LoginFailure {
        try {
            return claims.getStringClaim(name);
        } catch (ParseException e) {
            throw new LoginFailure(TOKEN_INVALID, name + " malformed");
        }
    }

    private static List<String> stringList(JWTClaimsSet claims, String name) {
        try {
            List<String> v = claims.getStringListClaim(name);
            return v == null ? List.of() : List.copyOf(v);
        } catch (ParseException e) {
            return List.of();
        }
    }

    /** 只接受站内路径（{@code ^/(?!/)[^\s]*$}），并拒绝反斜杠与控制字符；否则为 {@code /}。 */
    static String safeReturn(String value) {
        if (value == null || !SAFE_RETURN.matcher(value).matches() || value.indexOf('\\') >= 0) {
            return "/";
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return "/";
            }
        }
        return value;
    }

    static String s256(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String query(Map<String, String> q) {
        return q.entrySet().stream()
                .map(e -> e.getKey() + "=" + formEncode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String formEncode(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }

    private static String stripSlash(String v) {
        if (v == null) {
            return "";
        }
        return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
    }
}
