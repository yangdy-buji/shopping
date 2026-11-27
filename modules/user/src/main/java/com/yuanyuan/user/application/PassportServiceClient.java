package com.yuanyuan.user.application;

import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link PassportApi} 的实现（变更 5-#785）：client_credentials 向 {@code {issuer}/oauth2/token} 取令牌（HTTP Basic 客户端认证），
 * 按 scope 缓存到过期前 60 秒；目录登记、成员查询与外部 ID 用 {@code rbac.catalog rbac.read}，导入与激活用 {@code rbac.import}。
 * 连接与读取超时都是 5 秒，不重试（调用方决定：目录登记记 WARN、对账下一轮再来）；迁移导入（一次性的运维命令，
 * Passport 逐个账号核对、规模随人数与映射文件增长）读取超时 2 分钟（2026-11-27 staging 72 行映射文件超过 5 秒）。
 *
 * <p>本类在 user 模块直接调用外部系统，是实施计划指定的例外（Passport 是员工身份与权限的来源，不属于任何 channel）。
 * 构造时不发任何请求；LOCAL 模式且未开 catalog-sync 时没有调用方，不会访问 Passport（Review Focus 4）。
 * 日志与异常信息不含令牌和 client_secret。
 */
@Component
public class PassportServiceClient implements PassportApi {

    private static final Logger log = LoggerFactory.getLogger(PassportServiceClient.class);

    static final String SCOPE_READ = "rbac.catalog rbac.read";
    static final String SCOPE_IMPORT = "rbac.import";
    static final Duration TIMEOUT = Duration.ofSeconds(5);
    static final Duration IMPORT_TIMEOUT = Duration.ofMinutes(2);
    /** 令牌在过期前这么久就不再使用。 */
    static final Duration EXPIRY_MARGIN = Duration.ofSeconds(60);

    private record CachedToken(String value, Instant usableUntil) {}

    private record Response(int status, byte[] body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final PassportProperties props;
    private final StaffAuthProperties auth;
    private final JsonMapper json;
    private final Clock clock;
    private final RestClient http;
    /** 迁移导入专用：读取超时 {@link #IMPORT_TIMEOUT}。 */
    private final RestClient bulk;

    private final Map<String, CachedToken> tokens = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public PassportServiceClient(PassportProperties props, StaffAuthProperties auth, JsonMapper json, Clock clock) {
        this(props, auth, json, clock, TIMEOUT, IMPORT_TIMEOUT);
    }

    PassportServiceClient(
            PassportProperties props,
            StaffAuthProperties auth,
            JsonMapper json,
            Clock clock,
            Duration timeout,
            Duration importTimeout) {
        this.props = props;
        this.auth = auth;
        this.json = json;
        this.clock = clock;
        HttpClient jdk = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.http = client(jdk, timeout);
        this.bulk = client(jdk, importTimeout);
    }

    private static RestClient client(HttpClient jdk, Duration readTimeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public void registerCatalog(String version) {
        PassportCatalog.Body body = PassportCatalog.body(auth.staffMode(), version);
        Response r = call(HttpMethod.PUT, appUri("/permission-catalog", null, Map.of()), SCOPE_READ, body);
        if (!r.ok()) {
            throw failure(r, null);
        }
    }

    @Override
    public Page<PassportMember> members(Instant updatedSince, String permission, String status, int page, int size) {
        Map<String, Object> query = new LinkedHashMap<>();
        if (updatedSince != null) {
            query.put("updatedSince", updatedSince.toString());
        }
        if (StringUtils.hasText(permission)) {
            query.put("permission", permission);
        }
        if (StringUtils.hasText(status)) {
            query.put("status", status);
        }
        query.put("page", page);
        query.put("size", size);
        Response r = call(HttpMethod.GET, appUri("/members", null, query), SCOPE_READ, null);
        if (!r.ok()) {
            throw failure(r, null);
        }
        return parse(
                r,
                b -> json.readValue(
                        b, json.getTypeFactory().constructParametricType(Page.class, PassportMember.class)));
    }

    @Override
    public java.util.Optional<PassportMember> member(String sub) {
        Response r = call(HttpMethod.GET, appUri("/members/{sub}", sub, Map.of()), SCOPE_READ, null);
        if (r.status() == 404 && "member_not_found".equals(errorCode(r))) {
            return java.util.Optional.empty();
        }
        if (!r.ok()) {
            throw failure(r, null);
        }
        return java.util.Optional.of(parse(r, b -> json.readValue(b, PassportMember.class)));
    }

    @Override
    public void putExternalId(String sub, long localId) {
        Response r = call(
                HttpMethod.PUT,
                appUri("/members/{sub}/external-id", sub, Map.of()),
                SCOPE_READ,
                Map.of("externalId", String.valueOf(localId)));
        if (!r.ok()) {
            throw failure(r, null);
        }
    }

    @Override
    public ImportReport importStaff(ImportRequest req, boolean dryRun) {
        Response r = call(bulk, HttpMethod.POST, appUri("/import", null, Map.of("dryRun", dryRun)), SCOPE_IMPORT, req);
        if (r.ok()) {
            return parse(r, b -> json.readValue(b, ImportReport.class));
        }
        ImportReport refused = null;
        if (r.status() == 409) {
            try {
                refused = json.readValue(r.body(), ImportReport.class);
            } catch (RuntimeException ignored) {
                // 非报告形状的 409（例如其他冲突），只带错误码
            }
        }
        throw failure(r, refused);
    }

    @Override
    public void sendActivation(String sub) {
        Response r = call(HttpMethod.POST, appUri("/members/{sub}/activation", sub, Map.of()), SCOPE_IMPORT, null);
        if (!r.ok()) {
            throw failure(r, null);
        }
    }

    // ---------------------------------------------------------------- 令牌

    /** 取可用令牌（缓存到过期前 60 秒）。 */
    String token(String scope) {
        Instant now = clock.instant();
        CachedToken cached = tokens.get(scope);
        if (cached != null && now.isBefore(cached.usableUntil())) {
            return cached.value();
        }
        String form = "grant_type=client_credentials&scope=" + URLEncoder.encode(scope, StandardCharsets.UTF_8);
        HttpHeaders headers = new HttpHeaders();
        // RFC 6749 §2.3.1：client_id 与 client_secret 先做 form 编码再 Basic
        headers.setBasicAuth(form(props.clientId()), form(props.clientSecret()));
        Response r = send(
                HttpMethod.POST,
                URI.create(issuer() + "/oauth2/token"),
                headers,
                MediaType.APPLICATION_FORM_URLENCODED,
                form.getBytes(StandardCharsets.UTF_8));
        if (!r.ok()) {
            throw failure(r, null);
        }
        JsonNode body = parse(r, json::readTree);
        String value = body.path("access_token").asString("");
        if (value.isEmpty()) {
            throw new PassportCallException(r.status(), "invalid_token_response", null, null);
        }
        long expiresIn = body.path("expires_in").asLong(0);
        tokens.put(scope, new CachedToken(value, now.plus(cacheFor(expiresIn))));
        return value;
    }

    /**
     * 令牌可复用多久：正常为 expires_in − 60 秒；expires_in 小于 120 秒时只用一半（不越过真实过期）；缺失或非正数时不缓存。
     */
    static Duration cacheFor(long expiresIn) {
        if (expiresIn <= 0) {
            log.debug("passport token response without usable expires_in; not caching");
            return Duration.ZERO;
        }
        if (expiresIn < 2 * EXPIRY_MARGIN.toSeconds()) {
            log.debug("passport token expires_in={}s is short; caching for half of it", expiresIn);
            return Duration.ofSeconds(expiresIn / 2);
        }
        return Duration.ofSeconds(expiresIn).minus(EXPIRY_MARGIN);
    }

    // ---------------------------------------------------------------- HTTP

    @FunctionalInterface
    private interface Parser<T> {
        T parse(byte[] body);
    }

    /** 解析响应体；失败包成 {@link PassportCallException}（error {@code invalid_response}），不带响应原文。 */
    private static <T> T parse(Response r, Parser<T> parser) {
        try {
            return parser.parse(r.body());
        } catch (RuntimeException e) {
            throw new PassportCallException(r.status(), "invalid_response", null, e);
        }
    }

    /**
     * 带令牌调用；401，或 403 {@code insufficient_scope}（例如客户端刚被授予新 scope、缓存的令牌还是旧的）时，
     * 丢弃缓存的令牌重取一次。
     */
    private Response call(HttpMethod method, URI uri, String scope, Object body) {
        return call(http, method, uri, scope, body);
    }

    private Response call(RestClient client, HttpMethod method, URI uri, String scope, Object body) {
        byte[] payload = body == null ? null : json.writeValueAsBytes(body);
        Response r = sendWithToken(client, method, uri, scope, payload);
        if (r.status() == 401 || (r.status() == 403 && "insufficient_scope".equals(errorCode(r)))) {
            tokens.remove(scope);
            r = sendWithToken(client, method, uri, scope, payload);
        }
        return r;
    }

    private Response sendWithToken(RestClient client, HttpMethod method, URI uri, String scope, byte[] payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token(scope));
        return send(client, method, uri, headers, payload == null ? null : MediaType.APPLICATION_JSON, payload);
    }

    private Response send(HttpMethod method, URI uri, HttpHeaders headers, MediaType type, byte[] payload) {
        return send(http, method, uri, headers, type, payload);
    }

    private Response send(
            RestClient client, HttpMethod method, URI uri, HttpHeaders headers, MediaType type, byte[] payload) {
        try {
            RestClient.RequestBodySpec spec = client.method(method)
                    .uri(uri)
                    .headers(h -> h.addAll(headers))
                    .accept(MediaType.APPLICATION_JSON);
            if (payload != null) {
                spec.contentType(type).body(payload);
            }
            return spec.exchange((req, res) ->
                    new Response(res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (RuntimeException e) {
            // 连接失败、超时；异常信息只含地址与异常类型，不含请求头
            throw new PassportCallException(0, "unavailable", null, e);
        }
    }

    /** {@code {issuer}/api/service/apps/{appKey}<suffix>}；路径变量与查询参数都经编码。 */
    private URI appUri(String suffix, String sub, Map<String, ?> query) {
        UriComponentsBuilder b = UriComponentsBuilder.fromUriString(issuer())
                .path("/api/service/apps/{appKey}")
                .path(suffix);
        query.forEach((k, v) -> b.queryParam(k, "{q_" + k + "}"));
        Map<String, Object> vars = new HashMap<>();
        vars.put("appKey", props.appKey());
        if (sub != null) {
            vars.put("sub", sub);
        }
        query.forEach((k, v) -> vars.put("q_" + k, String.valueOf(v)));
        return b.encode().buildAndExpand(vars).toUri();
    }

    private String issuer() {
        String issuer = props.issuer();
        if (!StringUtils.hasText(issuer)) {
            throw new PassportCallException(0, "issuer_not_configured", null, null);
        }
        return issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
    }

    private PassportCallException failure(Response r, ImportReport report) {
        String code = errorCode(r);
        return new PassportCallException(r.status(), code == null ? "http_" + r.status() : code, report, null);
    }

    /** 响应体中的 {@code error}；不是 JSON 或没有该字段时为 null。 */
    private String errorCode(Response r) {
        try {
            String code = json.readTree(r.body()).path("error").asString("");
            return code.isEmpty() ? null : code;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String form(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
