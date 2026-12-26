package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 支付宝登录换码（cn-#122）：请求按 RSA2 签名、应答逐字验签；没配齐或密钥写错时不可用但不影响启动。 */
class AlipayLoginClientTest {

    static final KeyPair APP = rsa();
    static final KeyPair ALIPAY = rsa();
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-25T18:30:00Z"), ZoneOffset.UTC);

    HttpServer server;
    volatile String reply;
    volatile Map<String, String> sent;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> p = new TreeMap<>();
            for (String pair : body.split("&")) {
                int i = pair.indexOf('=');
                p.put(pair.substring(0, i), URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
            sent = p;
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html;charset=utf-8");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static KeyPair rsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String b64(java.security.Key k) {
        return Base64.getEncoder().encodeToString(k.getEncoded());
    }

    static String sign(PrivateKey key, String content) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(content.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    AlipayLoginClient client(boolean enabled, String appId, String appKey, String alipayKey) {
        return new AlipayLoginClient(
                RestClient.create(),
                JsonMapper.builder().build(),
                CLOCK,
                enabled,
                appId,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do",
                AlipayLoginConfiguration.LIVE_AUTHORIZE,
                appKey,
                alipayKey);
    }

    AlipayLoginClient client() {
        return client(true, "2021000000000001", b64(APP.getPrivate()), b64(ALIPAY.getPublic()));
    }

    private static String response(String node, String signature) {
        return "{\"alipay_system_oauth_token_response\":" + node + ",\"sign\":\"" + signature + "\"}";
    }

    @Test
    void exchangesTheCodeForAnOpenIdWithASignedRequest() throws Exception {
        // 节点里带转义引号与括号：验签内容须是逐字原文
        String node = "{\"open_id\":\"074a1Cc\",\"access_token\":\"auth\\\"}usrB1\", \"expires_in\":300}";
        reply = response(node, sign(ALIPAY.getPrivate(), node));

        assertThat(client().exchange("c+/=1")).isEqualTo("074a1Cc");

        assertThat(sent)
                .containsEntry("app_id", "2021000000000001")
                .containsEntry("method", "alipay.system.oauth.token")
                .containsEntry("grant_type", "authorization_code")
                .containsEntry("code", "c+/=1")
                .containsEntry("sign_type", "RSA2")
                .containsEntry("timestamp", "2026-12-26 02:30:00")
                .doesNotContainKey("biz_content");
        String content = sent.entrySet().stream()
                .filter(e -> !e.getKey().equals("sign"))
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(APP.getPublic());
        v.update(content.getBytes(StandardCharsets.UTF_8));
        assertThat(v.verify(Base64.getDecoder().decode(sent.get("sign")))).isTrue();
    }

    @Test
    void fallsBackToTheUserIdWhenOpenIdIsNotEnabled() throws Exception {
        String node = "{\"user_id\":\"2088102150477652\",\"access_token\":\"x\"}";
        reply = response(node, sign(ALIPAY.getPrivate(), node));
        assertThat(client().exchange("c")).isEqualTo("2088102150477652");
    }

    /** 成功应答没有 code 字段，没签名或签名不对的一律不认，否则伪造应答能登录任何人的账号。 */
    @Test
    void unsignedOrForgedResponsesAreRejected() throws Exception {
        String node = "{\"user_id\":\"2088102150477652\"}";
        reply = "{\"alipay_system_oauth_token_response\":" + node + "}";
        fails("bad signature");
        reply = response(node, sign(APP.getPrivate(), node));
        fails("bad signature");
        reply = response("{\"user_id\":\"2088000000000000\"}", sign(ALIPAY.getPrivate(), node));
        fails("bad signature");
    }

    @Test
    void alipayErrorsSurfaceOnlyTheErrorCode() {
        reply =
                "{\"error_response\":{\"code\":\"40002\",\"msg\":\"Invalid Arguments\",\"sub_code\":\"isv.code-invalid\","
                        + "\"sub_msg\":\"授权码code无效\"}}";
        fails("isv.code-invalid");
        reply = "<html>busy</html>";
        fails("unreadable response");
    }

    private void fails(String reason) {
        assertThatThrownBy(() -> client().exchange("c"))
                .isInstanceOf(AlipayLoginClient.AlipayLoginException.class)
                .hasMessage(reason);
    }

    @Test
    void authorizationUrlEncodesTheCallback() {
        assertThat(client().authorizationUrl("https://www.vsshop.test/api/cb", "st-1"))
                .isEqualTo("https://openauth.alipay.com/oauth2/publicAppAuthorize.htm?app_id=2021000000000001"
                        + "&scope=auth_user&redirect_uri=https%3A%2F%2Fwww.vsshop.test%2Fapi%2Fcb&state=st-1");
    }

    @Test
    void unusableWhenDisabledIncompleteOrMalformed() {
        String app = b64(APP.getPrivate());
        String pub = b64(ALIPAY.getPublic());
        assertThat(client().usable()).isTrue();
        assertThat(client(false, "2021", app, pub).usable()).isFalse();
        assertThat(client(true, " ", app, pub).usable()).isFalse();
        assertThat(client(true, "2021", null, pub).usable()).isFalse();
        assertThat(client(true, "2021", app, "not a key").usable()).isFalse();
        String pem = "-----BEGIN PRIVATE KEY-----\n" + app + "\n-----END PRIVATE KEY-----";
        assertThat(client(true, "2021", pem, pub).usable()).isTrue();
    }

    @Test
    void authorizePageFollowsTheGateway() {
        assertThat(props(null, null).authorize()).isEqualTo(AlipayLoginConfiguration.LIVE_AUTHORIZE);
        assertThat(props("https://openapi-sandbox.dl.alipaydev.com/gateway.do", "")
                        .authorize())
                .isEqualTo(AlipayLoginConfiguration.SANDBOX_AUTHORIZE);
        assertThat(props(null, "http://mock/auth").authorize()).isEqualTo("http://mock/auth");
    }

    private static AlipayLoginConfiguration.AlipayLoginProperties props(String gateway, String authorize) {
        return new AlipayLoginConfiguration.AlipayLoginProperties(true, "2021", gateway, authorize, null, null);
    }
}
