package com.yuanyuan.channel.logistics.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** 地址校验熔断：打开时不发请求、抛调用方已有降级的错误码；4xx 不算故障；半开恢复。 */
class AddressVerifierBreakerTest {

    static final String OK = "{\"street1\":\"1 MAIN ST\",\"city\":\"CITY\",\"state\":\"CA\",\"zip\":\"90001\","
            + "\"country\":\"US\",\"verifications\":{\"delivery\":{\"success\":true,\"errors\":[]}}}";
    static final AddressVerifier.AddressInput INPUT =
            new AddressVerifier.AddressInput("n", "p", "1 Main St", null, "City", "CA", "90001", "US");

    record Reply(int status, String body) {}

    HttpServer server;
    final AtomicReference<Reply> reply = new AtomicReference<>(new Reply(200, OK));
    final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            hits.incrementAndGet();
            Reply r = reply.get();
            byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(r.status(), b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                ex.getResponseBody().write(b);
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    EasyPostAddressVerifier verifier(Duration openWait) {
        RestClient http = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .build();
        return new EasyPostAddressVerifier(
                http,
                EasyPostAddressVerifier.breaker(
                        new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, openWait, 2), null));
    }

    static void assertUnavailable(AddressVerifier v) {
        assertThatThrownBy(() -> v.verify(INPUT))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE.code());
    }

    @Test
    void opensOnOutageAndRecoversThroughHalfOpen() throws Exception {
        EasyPostAddressVerifier v = verifier(Duration.ofMillis(150));
        reply.set(new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(v);
        }
        int sent = hits.get();
        assertUnavailable(v);
        assertThat(hits).hasValue(sent);
        reply.set(new Reply(200, OK));
        Thread.sleep(400);
        assertThat(v.verify(INPUT).deliverable()).isTrue();
        assertThat(v.verify(INPUT).deliverable()).isTrue();
    }

    @Test
    void badRequestsAreNotAnOutageButAuthFailuresAre() {
        EasyPostAddressVerifier v = verifier(Duration.ofMinutes(5));
        reply.set(new Reply(422, "{\"error\":{\"code\":\"ADDRESS.VERIFY.FAILURE\"}}"));
        for (int i = 0; i < 8; i++) {
            assertUnavailable(v);
        }
        assertThat(hits).hasValue(8);
        // 4xx 记成功，再 8 次 401 才到 50%：第 16 次之后打开，后面不再发
        reply.set(new Reply(401, "{}"));
        for (int i = 0; i < 12; i++) {
            assertUnavailable(v);
        }
        assertThat(hits).hasValue(16);
    }

    @Test
    void emptyResponseIsUnavailableNotNpe() {
        EasyPostAddressVerifier v = verifier(Duration.ofMinutes(5));
        reply.set(new Reply(200, ""));
        assertUnavailable(v);
    }

    @Test
    void onlyAddressVerifyErrorsCount() {
        assertThat(EasyPostAddressVerifier.isOutage(new IllegalStateException()))
                .isFalse();
        assertThat(EasyPostAddressVerifier.isOutage(new BizException(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE)))
                .isFalse();
        assertThat(EasyPostAddressVerifier.isOutage(
                        new BizException(LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE)))
                .isTrue();
    }
}
