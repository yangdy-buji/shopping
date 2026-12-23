package com.yuanyuan.channel.open.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.open.api.HumanVerificationApi;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Turnstile 适配：本地桩服务代替 siteverify（不访问外部网络），按官方测试 secret 模拟“总是通过 / 总是失败”。 */
class TurnstileVerifierTest {

    static final String PASS_SECRET = "1x0000000000000000000000000000000AA";
    static final String FAIL_SECRET = "2x0000000000000000000000000000000AA";
    static final String SITE_KEY = "1x00000000000000000000AA";

    HttpServer server;
    final AtomicReference<String> lastForm = new AtomicReference<>();
    String url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/siteverify", ex -> {
            String form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastForm.set(URLDecoder.decode(form, StandardCharsets.UTF_8));
            String body = form.contains("secret=" + PASS_SECRET)
                    ? "{\"success\":true,\"error-codes\":[]}"
                    : "{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}";
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/siteverify";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void disabledByDefaultHasNoProviderAndNeverPasses() {
        TurnstileVerifier v = new TurnstileVerifier(false, SITE_KEY, PASS_SECRET, url);
        assertThat(v.enabled()).isFalse();
        assertThat(v.provider()).isNull();
        assertThat(v.siteKey()).isNull();
        assertThat(v.verify("XXXX.DUMMY.TOKEN.XXXX", "1.2.3.4").success()).isFalse();
        assertThat(lastForm.get()).isNull();
    }

    @Test
    void enabledWithoutKeysStaysOff() {
        TurnstileVerifier v = new TurnstileVerifier(true, SITE_KEY, " ", url);
        assertThat(v.enabled()).isFalse();
        assertThat(v.provider()).isNull();
    }

    @Test
    void passingSecretVerifiesAndSendsRemoteIp() {
        TurnstileVerifier v = new TurnstileVerifier(true, SITE_KEY, PASS_SECRET, url);
        assertThat(v.provider()).isEqualTo(HumanVerificationApi.TURNSTILE);
        assertThat(v.siteKey()).isEqualTo(SITE_KEY);
        HumanVerificationApi.Verification r = v.verify("XXXX.DUMMY.TOKEN.XXXX", "203.0.113.9");
        assertThat(r.success()).isTrue();
        assertThat(lastForm.get()).contains("response=XXXX.DUMMY.TOKEN.XXXX").contains("remoteip=203.0.113.9");
    }

    @Test
    void failingSecretAndBadTokensAreRejected() {
        TurnstileVerifier v = new TurnstileVerifier(true, SITE_KEY, FAIL_SECRET, url);
        HumanVerificationApi.Verification r = v.verify("XXXX.DUMMY.TOKEN.XXXX", null);
        assertThat(r.success()).isFalse();
        assertThat(r.errorCodes()).containsExactly("invalid-input-response");
        assertThat(v.verify("", null).errorCodes()).containsExactly("missing-input");
        assertThat(v.verify("x".repeat(TurnstileVerifier.MAX_TOKEN_LENGTH + 1), null)
                        .errorCodes())
                .containsExactly("missing-input");
    }

    @Test
    void unreachableEndpointFailsClosed() {
        server.stop(0);
        TurnstileVerifier v = new TurnstileVerifier(true, SITE_KEY, PASS_SECRET, url);
        assertThat(v.verify("XXXX.DUMMY.TOKEN.XXXX", null).errorCodes()).containsExactly("unavailable");
    }

    /** 对端不回话：读超时兜住，按不可用处理（变更 iteration-5 #303）。 */
    @Test
    void silentEndpointFailsClosedWithinTheConfiguredTimeout() throws IOException {
        try (java.net.ServerSocket silent = new java.net.ServerSocket(0)) {
            HumanVerificationApi api = new HumanVerificationConfiguration()
                    .humanVerificationApi(
                            true,
                            SITE_KEY,
                            PASS_SECRET,
                            "http://127.0.0.1:" + silent.getLocalPort() + "/siteverify",
                            java.time.Duration.ofMillis(200),
                            java.time.Duration.ofMillis(200),
                            new AliyunCaptchaProperties(
                                    false, "", "", "", "", "https://captcha.cn-shanghai.aliyuncs.com", null, null),
                            java.time.Clock.systemUTC());
            long start = System.nanoTime();
            assertThat(api.verify("XXXX.DUMMY.TOKEN.XXXX", null).errorCodes()).containsExactly("unavailable");
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - start))
                    .isLessThan(java.time.Duration.ofSeconds(5));
        }
    }
}
