package com.yuanyuan.channel.open.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.open.api.HumanVerificationApi;
import com.yuanyuan.common.crypto.Hashes;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 阿里云验证码 2.0 适配（cn-#98）：本地桩服务代替阿里云，核对签名、表单与通过 / 失败 / 不可用的处置。 */
class AliyunCaptchaVerifierTest {

    static final String SECRET = "test-secret";
    static final String TOKEN = "{\"sceneId\":\"s1\",\"data\":\"a+b/c==\"}";

    HttpServer server;
    String url;
    final AtomicInteger calls = new AtomicInteger();
    volatile int status = 200;
    volatile String response = passed(true, "T001");
    volatile Headers headers;
    volatile String form;

    static String passed(boolean ok, String code) {
        return "{\"Code\":\"Success\",\"Success\":true,\"Result\":{\"VerifyResult\":" + ok + ",\"VerifyCode\":\"" + code
                + "\"}}";
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            calls.incrementAndGet();
            headers = ex.getRequestHeaders();
            form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] b = response.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    AliyunCaptchaVerifier verifier(boolean enabled, String secret) {
        return new AliyunCaptchaVerifier(
                new AliyunCaptchaProperties(
                        enabled, "pfx1", "s1", "test-ak", secret, url, Duration.ofSeconds(2), Duration.ofSeconds(3)),
                Clock.fixed(Instant.parse("2026-12-23T00:00:00.123Z"), ZoneOffset.UTC));
    }

    @Test
    void offUntilEnabledAndFullyConfigured() {
        for (AliyunCaptchaVerifier v : new AliyunCaptchaVerifier[] {verifier(false, SECRET), verifier(true, " ")}) {
            assertThat(v.enabled()).isFalse();
            assertThat(v.provider()).isNull();
            assertThat(v.siteKey()).isNull();
            assertThat(v.verify(TOKEN, "1.2.3.4").success()).isFalse();
        }
        assertThat(calls).hasValue(0);
    }

    @Test
    void passesTheTokenUnchangedWithAValidV3Signature() {
        AliyunCaptchaVerifier v = verifier(true, SECRET);
        assertThat(v.provider()).isEqualTo(HumanVerificationApi.ALIYUN_CAPTCHA);
        assertThat(v.siteKey()).isEqualTo("pfx1:s1");
        assertThat(v.verify(TOKEN, "1.2.3.4").success()).isTrue();

        assertThat(form)
                .isEqualTo("CaptchaVerifyParam=%7B%22sceneId%22%3A%22s1%22%2C%22data%22%3A%22a%2Bb%2Fc%3D%3D%22%7D"
                        + "&SceneId=s1");
        assertThat(headers.getFirst("x-acs-action")).isEqualTo("VerifyIntelligentCaptcha");
        assertThat(headers.getFirst("x-acs-date")).isEqualTo("2026-12-23T00:00:00Z");
        // 按收到的请求头重算签名
        String signed = "content-type;host;x-acs-action;x-acs-content-sha256;x-acs-date;x-acs-signature-nonce;"
                + "x-acs-version";
        StringBuilder canonical = new StringBuilder("POST\n/\n\n");
        for (String h : signed.split(";")) {
            canonical.append(h).append(':').append(headers.getFirst(h)).append('\n');
        }
        canonical.append('\n').append(signed).append('\n').append(Hashes.sha256Hex(form));
        String signature = Hashes.hmacSha256Hex(
                SECRET.getBytes(StandardCharsets.UTF_8), "ACS3-HMAC-SHA256\n" + Hashes.sha256Hex(canonical.toString()));
        assertThat(headers.getFirst("Authorization"))
                .isEqualTo("ACS3-HMAC-SHA256 Credential=test-ak,SignedHeaders=" + signed + ",Signature=" + signature);
    }

    @Test
    void rejectionCarriesTheVerifyCode() {
        response = passed(false, "F008");
        HumanVerificationApi.Verification r = verifier(true, SECRET).verify(TOKEN, null);
        assertThat(r.success()).isFalse();
        assertThat(r.errorCodes()).containsExactly("F008");
        assertThat(calls).hasValue(1);
    }

    @Test
    void serverErrorsAreRetriedOnceAndNeverPass() {
        status = 500;
        assertThat(verifier(true, SECRET).verify(TOKEN, null).errorCodes()).containsExactly("unavailable");
        assertThat(calls).hasValue(2);
    }

    @Test
    void permissionErrorsAreNotRetried() {
        status = 403;
        assertThat(verifier(true, SECRET).verify(TOKEN, null).success()).isFalse();
        assertThat(calls).hasValue(1);
    }

    @Test
    void missingOrOversizedTokenIsRejectedLocally() {
        AliyunCaptchaVerifier v = verifier(true, SECRET);
        assertThat(v.verify(" ", null).errorCodes()).containsExactly("missing-input");
        assertThat(v.verify("x".repeat(AliyunCaptchaVerifier.MAX_TOKEN_LENGTH + 1), null)
                        .success())
                .isFalse();
        assertThat(calls).hasValue(0);
    }
}
