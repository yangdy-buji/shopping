package com.yuanyuan.channel.logistics.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

/** EasyPost 地址校验：对端不回话时按配置的读超时结束（变更 iteration-5 #303）。 */
class LogisticsTimeoutTest {

    @Test
    void addressVerifierIsBoundedByTheConfiguredTimeout() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            AddressVerifier v = new LogisticsChannelConfiguration()
                    .addressVerifier(
                            "easypost",
                            "http://127.0.0.1:" + silent.getLocalPort(),
                            "key",
                            Duration.ofMillis(200),
                            Duration.ofMillis(200),
                            new MockEnvironment(),
                            new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
            long start = System.nanoTime();
            assertThatThrownBy(() -> v.verify(
                            new AddressVerifier.AddressInput("n", "p", "1 Main St", null, "City", "CA", "90001", "US")))
                    .isInstanceOf(BizException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    void labelProviderBeanTakesTheConfiguredTimeouts() {
        assertThat(new LogisticsChannelConfiguration()
                        .easyPostLogisticsProvider(
                                "http://127.0.0.1:1",
                                "",
                                "",
                                "",
                                Duration.ofMillis(200),
                                Duration.ofMillis(200),
                                null,
                                new MockEnvironment(),
                                new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class)))
                .isNotNull();
    }
}
