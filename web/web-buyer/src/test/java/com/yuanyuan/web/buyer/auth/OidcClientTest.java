package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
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
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** 模拟身份提供方（JWKS + token 端点），覆盖 id_token 的签名、aud、nonce 校验与 PKCE 参数。 */
class OidcClientTest {

    HttpServer server;
    RSAKey signingKey;
    final AtomicReference<String> idToken = new AtomicReference<>();
    final AtomicReference<String> lastTokenRequest = new AtomicReference<>();
    String base;
    final OidcClient client = new OidcClient(RestClient.create(), Clock.systemUTC());

    @BeforeEach
    void start() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("k1").generate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/jwks", ex -> respond(ex, new JWKSet(signingKey.toPublicJWK()).toString()));
        server.createContext("/token", ex -> {
            lastTokenRequest.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(ex, "{\"access_token\":\"at\",\"id_token\":\"" + idToken.get() + "\",\"token_type\":\"Bearer\"}");
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    OidcProvider provider() {
        return new OidcProvider(
                "GOOGLE",
                "client-123",
                "secret",
                "https://accounts.example.test",
                base + "/auth",
                base + "/token",
                base + "/jwks",
                "openid email profile",
                false,
                null,
                null,
                null);
    }

    String sign(RSAKey key, String aud, String nonce, String issuer) throws Exception {
        Instant now = Instant.now();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(issuer)
                        .audience(aud)
                        .subject("google-sub-1")
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(600)))
                        .claim("nonce", nonce)
                        .claim("email", "ann@example.test")
                        .claim("email_verified", true)
                        .build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    void exchangesCodeAndVerifiesIdToken() throws Exception {
        OidcClient.Pending pending = client.newPending("google", "/cart");
        idToken.set(sign(signingKey, "client-123", pending.nonce(), "https://accounts.example.test"));

        OidcClient.VerifiedIdentity id = client.exchangeAndVerify(provider(), pending, "code-1", "http://localhost/cb");

        assertThat(id.subject()).isEqualTo("google-sub-1");
        assertThat(id.email()).isEqualTo("ann@example.test");
        assertThat(id.emailVerified()).isTrue();
        assertThat(lastTokenRequest.get())
                .contains("code_verifier=" + pending.codeVerifier())
                .contains("grant_type=authorization_code");
    }

    @Test
    void rejectsWrongNonceAudienceIssuerOrSignature() throws Exception {
        OidcClient.Pending pending = client.newPending("google", "/");
        idToken.set(sign(signingKey, "client-123", "other-nonce", "https://accounts.example.test"));
        assertThatThrownBy(() -> client.exchangeAndVerify(provider(), pending, "c", "r"))
                .hasMessageContaining("nonce");

        idToken.set(sign(signingKey, "someone-else", pending.nonce(), "https://accounts.example.test"));
        assertThatThrownBy(() -> client.exchangeAndVerify(provider(), pending, "c", "r"))
                .isInstanceOf(Exception.class);

        idToken.set(sign(signingKey, "client-123", pending.nonce(), "https://evil.example.test"));
        assertThatThrownBy(() -> client.exchangeAndVerify(provider(), pending, "c", "r"))
                .isInstanceOf(Exception.class);

        RSAKey attacker = new RSAKeyGenerator(2048).keyID("k1").generate();
        idToken.set(sign(attacker, "client-123", pending.nonce(), "https://accounts.example.test"));
        assertThatThrownBy(() -> client.exchangeAndVerify(provider(), pending, "c", "r"))
                .isInstanceOf(Exception.class);
    }

    @Test
    void authorizationUrlCarriesPkceStateAndNonce() {
        OidcClient.Pending pending = client.newPending("google", "/");
        String url = client.authorizationUrl(provider(), pending, "http://localhost/cb");
        assertThat(url)
                .startsWith(base + "/auth?response_type=code&client_id=client-123")
                .contains("code_challenge=" + OidcClient.s256(pending.codeVerifier()))
                .contains("code_challenge_method=S256")
                .contains("state=" + pending.state())
                .contains("nonce=" + pending.nonce());
        assertThat(SocialLoginController.safeNext("//evil.com")).isEqualTo("/");
        assertThat(SocialLoginController.safeNext("https://evil.com")).isEqualTo("/");
        assertThat(SocialLoginController.safeNext("/orders?x=1")).isEqualTo("/orders?x=1");
    }

    /** 开放重定向：查询参数解码后的控制字符（next=/%09/evil.com → "/\t/evil.com"，浏览器去掉 tab 后是 //evil.com）与反斜杠一律回落 "/"。 */
    @Test
    void safeNextRejectsControlCharsAndBackslashes() {
        for (String bad : new String[] {
            "/\t/evil.com",
            "/\n/evil.com",
            "/\r/evil.com",
            "/\u0000/evil.com",
            "/\u007f/evil.com",
            "//evil.com",
            "/\\evil.com",
            "/\\/evil.com",
            "/.//evil.com",
            "/a/..//evil.com",
            "https://evil.com",
            "evil.com",
            "",
            null
        }) {
            assertThat(SocialLoginController.safeNext(bad))
                    .as(String.valueOf(bad))
                    .isEqualTo("/");
        }
        assertThat(SocialLoginController.safeNext("/")).isEqualTo("/");
        assertThat(SocialLoginController.safeNext("/cart")).isEqualTo("/cart");
        assertThat(SocialLoginController.safeNext("/orders?x=1#top")).isEqualTo("/orders?x=1#top");
        // java.net.URI 不接受的字符（|、空格、{}）不应把正常站内路径打回首页
        assertThat(SocialLoginController.safeNext("/search?q=a|b c&f={x}")).isEqualTo("/search?q=a|b c&f={x}");
    }

    @Test
    void appleClientSecretIsEs256Jwt() throws Exception {
        ECKey ec = new ECKeyGenerator(Curve.P_256).keyID("APPLEKEY1").generate();
        String pem = pem(ec.toECPrivateKey().getEncoded());
        OidcProvider apple = new OidcProvider(
                "APPLE",
                "com.example.web",
                null,
                "https://appleid.apple.com",
                base + "/auth",
                base + "/token",
                base + "/jwks",
                "openid email name",
                true,
                "TEAM123",
                "APPLEKEY1",
                pem);
        SignedJWT secret = SignedJWT.parse(client.clientSecret(apple));
        assertThat(secret.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
        assertThat(secret.getHeader().getKeyID()).isEqualTo("APPLEKEY1");
        assertThat(secret.getJWTClaimsSet().getIssuer()).isEqualTo("TEAM123");
        assertThat(secret.getJWTClaimsSet().getSubject()).isEqualTo("com.example.web");
        assertThat(secret.verify(new com.nimbusds.jose.crypto.ECDSAVerifier(ec.toPublicJWK())))
                .isTrue();
        assertThat(client.authorizationUrl(apple, client.newPending("apple", "/"), "r"))
                .contains("response_mode=form_post");
    }

    /** 运行时生成的密钥包成 PKCS#8 PEM（标记分段拼接，避免密钥扫描把测试代码误判为私钥）。 */
    static String pem(byte[] pkcs8) {
        String label = "PRIVATE" + " KEY";
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder().encodeToString(pkcs8) + "\n-----END " + label
                + "-----";
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }
}
