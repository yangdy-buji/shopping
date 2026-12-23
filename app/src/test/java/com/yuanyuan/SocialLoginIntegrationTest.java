package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 社交登录端到端（模拟身份提供方 + 真实 HTTP）：Google 首次登录注册、state 不可重放、同邮箱账号须验证码确认绑定、
 * Apple 跨站 form_post 回调（无 Cookie、无 XSRF 头）与 ES256 client_secret。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 邮件路由到本类注册的捕获供应商（消息渠道 SPI，变更 iteration-4 #220）
            "shop.messaging.routes.email=capture"
        })
@ActiveProfiles({"web", "test"})
class SocialLoginIntegrationTest {

    static final HttpServer IDP;
    static final RSAKey SIGNING;
    static final ECKey APPLE_KEY;
    static final AtomicReference<Map<String, Object>> NEXT_CLAIMS = new AtomicReference<>();
    static final List<String> TOKEN_REQUESTS = new CopyOnWriteArrayList<>();
    static final String ISSUER = "https://idp.example.test";

    static {
        try {
            SIGNING = new RSAKeyGenerator(2048).keyID("idp-1").generate();
            APPLE_KEY = new ECKeyGenerator(Curve.P_256).keyID("APPLEKEY1").generate();
            IDP = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            IDP.createContext("/jwks", ex -> respond(ex, new JWKSet(SIGNING.toPublicJWK()).toString()));
            IDP.createContext("/token", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                TOKEN_REQUESTS.add(body);
                Map<String, Object> c = NEXT_CLAIMS.get();
                String aud = (String) c.get("aud");
                try {
                    Instant now = Instant.now();
                    JWTClaimsSet.Builder b = new JWTClaimsSet.Builder()
                            .issuer(ISSUER)
                            .audience(aud)
                            .subject((String) c.get("sub"))
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(now.plusSeconds(600)))
                            .claim("nonce", c.get("nonce"))
                            .claim("email", c.get("email"))
                            .claim("email_verified", true);
                    SignedJWT jwt = new SignedJWT(
                            new JWSHeader.Builder(JWSAlgorithm.RS256)
                                    .keyID("idp-1")
                                    .build(),
                            b.build());
                    jwt.sign(new RSASSASigner(SIGNING));
                    respond(ex, "{\"id_token\":\"" + jwt.serialize() + "\",\"token_type\":\"Bearer\"}");
                } catch (Exception e) {
                    throw new java.io.IOException(e);
                }
            });
            IDP.start();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @AfterAll
    static void stopIdp() {
        IDP.stop(0);
    }

    @DynamicPropertySource
    static void oidc(DynamicPropertyRegistry r) throws Exception {
        String base = "http://127.0.0.1:" + IDP.getAddress().getPort();
        for (String p : List.of("google", "apple")) {
            r.add("shop.oidc." + p + ".client-id", () -> p + "-client");
            r.add("shop.oidc." + p + ".issuer", () -> ISSUER);
            r.add("shop.oidc." + p + ".authorization-endpoint", () -> base + "/auth");
            r.add("shop.oidc." + p + ".token-endpoint", () -> base + "/token");
            r.add("shop.oidc." + p + ".jwks-uri", () -> base + "/jwks");
        }
        r.add("shop.oidc.google.client-secret", () -> "google-secret");
        r.add("shop.oidc.apple.team-id", () -> "TEAM123");
        r.add("shop.oidc.apple.key-id", () -> "APPLEKEY1");
        String label = "PRIVATE" + " KEY";
        String pem = "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder()
                        .encodeToString(APPLE_KEY.toECPrivateKey().getEncoded()) + "\n-----END " + label + "-----";
        r.add("shop.oidc.apple.private-key-pem", () -> pem);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        Mailbox mailbox() {
            return new Mailbox();
        }
    }

    static class Mailbox implements ChannelProvider {
        final List<OutboundMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public MessageChannel channel() {
            return MessageChannel.EMAIL;
        }

        @Override
        public String code() {
            return "capture";
        }

        @Override
        public Capabilities capabilities() {
            return new Capabilities(true, true);
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            sent.add(message);
            return new SendReceipt(MessageChannel.EMAIL, "test", "<" + sent.size() + "@test>");
        }

        /** 发给 to、主题含 subjectPart 的最后一封，见 {@link AccountFlowIntegrationTest#lastMail}。 */
        OutboundMessage last(String to, String subjectPart) {
            return AccountFlowIntegrationTest.lastMail(sent, to, subjectPart);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    Mailbox mail;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    com.yuanyuan.user.api.AuthApi authApi;

    final JsonMapper json = JsonMapper.builder().build();

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> delete(String path) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("X-XSRF-TOKEN", xsrf())
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> postJson(String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        /** 跨站表单 POST：不带 XSRF 头（Apple form_post）。 */
        HttpResponse<String> postForm(String path, String form) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(HttpRequest.BodyPublishers.ofString(form))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }

    /** 发起授权，返回授权地址中的查询参数（state、nonce、code_challenge 等）。 */
    Map<String, String> authorize(Browser b, String provider, String next) throws Exception {
        HttpResponse<String> r = b.get("/api/buyer/v1/auth/" + provider + "/authorize?next=" + next);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(302);
        String location = r.headers().firstValue("Location").orElseThrow();
        assertThat(location).startsWith("http://127.0.0.1:" + IDP.getAddress().getPort() + "/auth?");
        Map<String, String> q = new HashMap<>();
        for (String kv : URI.create(location).getRawQuery().split("&")) {
            String[] p = kv.split("=", 2);
            q.put(p[0], URLDecoder.decode(p[1], StandardCharsets.UTF_8));
        }
        return q;
    }

    void idpWillReturn(String aud, String sub, String email, String nonce) {
        NEXT_CLAIMS.set(Map.of("aud", aud, "sub", sub, "email", email, "nonce", nonce));
    }

    @Test
    void googleFirstLoginRegistersAndStateCannotBeReplayed() throws Exception {
        assertThat(json.readTree(new Browser()
                                .get("/api/buyer/v1/auth/providers")
                                .body())
                        .get("providers")
                        .toString())
                .contains("google")
                .contains("apple");
        Browser b = new Browser();
        Map<String, String> q = authorize(b, "google", "/cart");
        assertThat(q).containsEntry("code_challenge_method", "S256").containsKey("code_challenge");
        idpWillReturn("google-client", "g-sub-1", "g.user@example.test", q.get("nonce"));

        HttpResponse<String> cb = b.get("/api/buyer/v1/auth/google/callback?code=c1&state=" + q.get("state"));
        assertThat(cb.statusCode()).isEqualTo(302);
        assertThat(cb.headers().firstValue("Location").orElseThrow()).endsWith("/cart");
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
        assertThat(TOKEN_REQUESTS.getLast()).contains("code_verifier=").contains("client_secret=google-secret");
        assertThat(jdbc.sql("SELECT register_source FROM `user` WHERE email = 'g.user@example.test'")
                        .query(String.class)
                        .single())
                .isEqualTo("GOOGLE");

        // 同一个 state 不能再用
        HttpResponse<String> replay =
                new Browser().get("/api/buyer/v1/auth/google/callback?code=c1&state=" + q.get("state"));
        assertThat(replay.headers().firstValue("Location").orElseThrow()).endsWith("/login?social=error");
    }

    @Test
    void sameEmailAccountMustConfirmByEmailCodeBeforeBinding() throws Exception {
        // 已有邮箱验证码账号
        Browser owner = new Browser();
        String challenge = json.readTree(
                        owner.postJson("/api/buyer/v1/auth/otp/send", "{\"email\":\"bind.user@example.test\"}")
                                .body())
                .get("challengeId")
                .asString();
        String code =
                match(mail.last("bind.user@example.test", "verification code").subject(), "(\\d{6})");
        assertThat(owner.postJson(
                                "/api/buyer/v1/auth/otp/verify",
                                "{\"challengeId\":\"" + challenge
                                        + "\",\"email\":\"bind.user@example.test\",\"code\":\"" + code + "\"}")
                        .statusCode())
                .isEqualTo(200);

        // 有人用同邮箱的 Google 账号登录：不能直接登进去
        Browser b = new Browser();
        Map<String, String> q = authorize(b, "google", "/orders");
        idpWillReturn("google-client", "g-sub-2", "bind.user@example.test", q.get("nonce"));
        HttpResponse<String> cb = b.get("/api/buyer/v1/auth/google/callback?code=c2&state=" + q.get("state"));
        String location = cb.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("/login?social=bind&challengeId=").contains("email=b***%40example.test");
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);

        // 输入发到该邮箱的验证码后绑定
        String bindChallenge = match(location, "challengeId=(\\d+)");
        String bindCode =
                match(mail.last("bind.user@example.test", "verification code").subject(), "(\\d{6})");
        HttpResponse<String> wrong = b.postJson(
                "/api/buyer/v1/auth/social/bind",
                "{\"challengeId\":\"" + bindChallenge + "\",\"code\":\""
                        + (bindCode.equals("000000") ? "111111" : "000000") + "\"}");
        assertThat(wrong.statusCode()).isEqualTo(422);
        HttpResponse<String> bound = b.postJson(
                "/api/buyer/v1/auth/social/bind",
                "{\"challengeId\":\"" + bindChallenge + "\",\"code\":\"" + bindCode + "\"}");
        assertThat(bound.statusCode()).as(bound.body()).isEqualTo(200);
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM user_identity WHERE provider = 'GOOGLE' AND provider_subject = 'g-sub-2'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(mail.sent)
                .anyMatch(m ->
                        m.to().equals("bind.user@example.test") && m.subject().contains("Google sign-in added"));

        // 之后同一个 Google 账号直接登录
        Browser later = new Browser();
        Map<String, String> q2 = authorize(later, "google", "/");
        idpWillReturn("google-client", "g-sub-2", "bind.user@example.test", q2.get("nonce"));
        assertThat(later.get("/api/buyer/v1/auth/google/callback?code=c3&state=" + q2.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .endsWith("/");
        assertThat(later.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
    }

    /** 变更 iteration-5 #333：真实 HTTP 列出与解绑（Google 首次登录的账号）；未登录 401、未知提供方 404。 */
    @Test
    void identitiesOverHttp() throws Exception {
        assertThat(new Browser().get("/api/buyer/v1/auth/social/identities").statusCode())
                .isEqualTo(401);
        Browser b = new Browser();
        Map<String, String> q = authorize(b, "google", "/cart");
        String email = "http.unbind." + java.util.UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        idpWillReturn("google-client", "g-sub-" + email, email, q.get("nonce"));
        assertThat(b.get("/api/buyer/v1/auth/google/callback?code=c9&state=" + q.get("state"))
                        .statusCode())
                .isEqualTo(302);
        HttpResponse<String> list = b.get("/api/buyer/v1/auth/social/identities");
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        assertThat(json.readTree(list.body()).get(0).get("provider").asString()).isEqualTo("GOOGLE");
        assertThat(b.delete("/api/buyer/v1/auth/social/identities/github").statusCode())
                .isEqualTo(404);
        assertThat(b.delete("/api/buyer/v1/auth/social/identities/google").statusCode())
                .isIn(200, 204);
        assertThat(json.readTree(b.get("/api/buyer/v1/auth/social/identities").body()))
                .isEmpty();
    }

    /** 变更 iteration-5 #333：列出与解绑；解绑后发提醒邮件，再解绑幂等。 */
    @Test
    void boundIdentityCanBeListedAndRemoved() throws Exception {
        String email = "unbind." + java.util.UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long userId = jdbc.sql("SELECT COALESCE(MAX(id), 0) + 1000 FROM `user`")
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO `user` (id, email, email_verified, register_source, created_at, updated_at)"
                        + " VALUES (?, ?, 1, 'OTP', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(userId, email)
                .update();
        jdbc.sql("INSERT INTO user_identity (id, user_id, provider, provider_subject, created_at)"
                        + " VALUES (?, ?, 'GOOGLE', ?, UTC_TIMESTAMP(3))")
                .params(userId, userId, "sub-" + userId)
                .update();
        assertThat(authApi.listSocialIdentities(userId))
                .extracting(com.yuanyuan.user.api.AuthApi.SocialIdentityView::provider)
                .containsExactly("GOOGLE");
        authApi.unbindSocial(userId, "GOOGLE");
        assertThat(authApi.listSocialIdentities(userId)).isEmpty();
        authApi.unbindSocial(userId, "GOOGLE");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE template_code = 'AUTH_SOCIAL_UNBOUND'"
                                + " AND recipient_id = ?")
                        .param(userId)
                        .query(Integer.class)
                        .single())
                .as("再解绑不重复发信")
                .isEqualTo(1);
    }

    @Test
    void appleCrossSiteFormPostCallbackWithoutCookies() throws Exception {
        Browser started = new Browser();
        Map<String, String> q = authorize(started, "apple", "/account");
        assertThat(q).containsEntry("response_mode", "form_post");
        idpWillReturn("apple-client", "apple-sub-1", "relay123@privaterelay.appleid.com", q.get("nonce"));

        // Apple 从 appleid.apple.com 跨站 POST 回来：浏览器不带 SameSite=Lax 的会话 Cookie，也没有 XSRF 头
        // 例外是浏览器绑定 Cookie（生产为 SameSite=None，跨站 POST 也带；全局 review 2026-12-19 S-02）
        Browser crossSite = new Browser();
        started.cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("SHOP_OIDC_BIND"))
                .forEach(c -> crossSite.cookies.getCookieStore().add(crossSite.uri("/"), c));
        HttpResponse<String> cb =
                crossSite.postForm("/api/buyer/v1/auth/apple/callback", "code=a1&state=" + q.get("state"));
        assertThat(cb.statusCode()).as(cb.body()).isEqualTo(302);
        assertThat(cb.headers().firstValue("Location").orElseThrow()).endsWith("/account");
        assertThat(crossSite.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // client_secret 是用 .p8 私钥签名的 ES256 JWT
        String secret = match(TOKEN_REQUESTS.getLast(), "client_secret=([^&]+)");
        SignedJWT jwt = SignedJWT.parse(URLDecoder.decode(secret, StandardCharsets.UTF_8));
        assertThat(jwt.verify(new ECDSAVerifier(APPLE_KEY.toPublicJWK()))).isTrue();
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("TEAM123");
    }

    static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(1);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }
}
