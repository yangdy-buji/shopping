package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.guard.ShopInvocationGuard;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 地址校验熔断：打开时不发请求、抛调用方已有降级的错误码；4xx 不算故障；半开恢复。
 *
 * <p>平台 SPI 计划 M3：由 channel-logistics 搬来，用例名与断言不变，只改构造方式——熔断从 {@code EasyPostAddressVerifier.breaker} 换成运行时按
 * {@code @SpiOperation(breakerGroup = "address")} 建的 {@code easypost-address}，校验经 {@link AddressVerifierSpiAdapter} 调从 zip 解压的接入包，
 * 渠道是 {@link EasyPostStub}（设了线程池）。{@code onlyAddressVerifyErrorsCount} 原来直接测旧类的 {@code isOutage}，改为测运行时同一口径的
 * {@link ShopInvocationGuard#outage}（包把 400 / 404 / 422 报成 INVALID_REQUEST，把 5xx、401 / 403、429 报成计入熔断的分类）。
 */
class AddressVerifierBreakerTest {

    static final AddressVerifier.AddressInput INPUT =
            new AddressVerifier.AddressInput("n", "p", "1 Main St", null, "City", "CA", "90001", "US");

    @TempDir
    Path tmp;

    EasyPostStub server;

    @BeforeEach
    void start() {
        server = new EasyPostStub();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    ApplicationContextRunner verifier(Duration openWait) {
        return EasyPostStub.runtime(tmp.resolve("work"), server.baseUrl(), openWait);
    }

    static AddressVerifier adapter(SpiInvoker invoker) {
        return new AddressVerifierSpiAdapter(invoker, "vsmall.2c");
    }

    static void assertUnavailable(AddressVerifier v) {
        assertThatThrownBy(() -> v.verify(INPUT))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE.code());
    }

    @Test
    void opensOnOutageAndRecoversThroughHalfOpen() {
        verifier(Duration.ofSeconds(1)).run(ctx -> {
            AddressVerifier v = adapter(ctx.getBean(SpiInvoker.class));
            server.addressStatus = 503;
            server.addressBody = "{}";
            for (int i = 0; i < 4; i++) {
                assertUnavailable(v);
            }
            int sent = server.addresses.get();
            assertUnavailable(v);
            assertThat(server.addresses).hasValue(sent);
            server.addressStatus = 200;
            server.addressBody = EasyPostStub.ADDRESS_OK;
            Thread.sleep(1500);
            assertThat(v.verify(INPUT).deliverable()).isTrue();
            assertThat(v.verify(INPUT).deliverable()).isTrue();
        });
    }

    @Test
    void badRequestsAreNotAnOutageButAuthFailuresAre() {
        verifier(Duration.ofMinutes(5)).run(ctx -> {
            AddressVerifier v = adapter(ctx.getBean(SpiInvoker.class));
            server.addressStatus = 422;
            server.addressBody = "{\"error\":{\"code\":\"ADDRESS.VERIFY.FAILURE\"}}";
            for (int i = 0; i < 8; i++) {
                assertUnavailable(v);
            }
            assertThat(server.addresses).hasValue(8);
            // 4xx 记成功，再 8 次 401 才到 50%：第 16 次之后打开，后面不再发
            server.addressStatus = 401;
            server.addressBody = "{}";
            for (int i = 0; i < 12; i++) {
                assertUnavailable(v);
            }
            assertThat(server.addresses).hasValue(16);
        });
    }

    @Test
    void emptyResponseIsUnavailableNotNpe() {
        verifier(Duration.ofMinutes(5)).run(ctx -> {
            AddressVerifier v = adapter(ctx.getBean(SpiInvoker.class));
            server.addressStatus = 200;
            server.addressBody = "";
            assertUnavailable(v);
        });
    }

    @Test
    void onlyAddressVerifyErrorsCount() {
        assertThat(ShopInvocationGuard.outage(SpiException.invalidRequest("422")))
                .isFalse();
        assertThat(ShopInvocationGuard.outage(SpiException.businessRejected("ADDRESS_INVALID", "x")))
                .isFalse();
        assertThat(ShopInvocationGuard.outage(SpiException.retryable("503"))).isTrue();
        assertThat(ShopInvocationGuard.outage(SpiException.authFailed("401"))).isTrue();
    }
}
