package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * EasyPost 地址校验：对端不回话时按配置的读超时结束（变更 iteration-5 #303）。
 *
 * <p>平台 SPI 计划 M3：由 channel-logistics 搬来。超时现在是连接 {@code easypost-main} 的参数（{@code address-read-timeout}、{@code read-timeout}，
 * 取值仍引用 {@code shop.channel.easypost.*}），由接入包读取；第二个用例原来只断言「面单 Bean 接受超时配置」，改为经接入包购买、对端不回话时按
 * {@code read-timeout} 结束。
 */
class LogisticsTimeoutTest {

    @TempDir
    Path tmp;

    @Test
    void addressVerifierIsBoundedByTheConfiguredTimeout() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            EasyPostStub.runtime(
                            tmp.resolve("work"),
                            "http://127.0.0.1:" + silent.getLocalPort(),
                            Duration.ofMinutes(5),
                            "shop.biz.connections.easypost-main.settings.address-connect-timeout=PT0.2S",
                            "shop.biz.connections.easypost-main.settings.address-read-timeout=PT0.2S")
                    .run(ctx -> {
                        AddressVerifier v = new AddressVerifierSpiAdapter(ctx.getBean(SpiInvoker.class), "vsmall.2c");
                        long start = System.nanoTime();
                        assertThatThrownBy(() -> v.verify(new AddressVerifier.AddressInput(
                                        "n", "p", "1 Main St", null, "City", "CA", "90001", "US")))
                                .isInstanceOf(BizException.class);
                        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
                    });
        }
    }

    @Test
    void labelProviderBeanTakesTheConfiguredTimeouts() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            EasyPostStub.runtime(
                            tmp.resolve("work"),
                            "http://127.0.0.1:" + silent.getLocalPort(),
                            Duration.ofMinutes(5),
                            "shop.biz.connections.easypost-main.settings.connect-timeout=PT0.2S",
                            "shop.biz.connections.easypost-main.settings.read-timeout=PT0.2S")
                    .run(ctx -> {
                        ShippingSpiAdapter p = new ShippingSpiAdapter(
                                "easypost", ctx.getBean(SpiInvoker.class), EasyPostStub.mappings(), "vsmall.2c");
                        long start = System.nanoTime();
                        assertThatThrownBy(() -> p.createShipment(
                                        new CreateShipmentCommand("K", null, "shp_1|rate_1", "PDF", "PKG")))
                                .isInstanceOfSatisfying(
                                        BizException.class,
                                        e -> assertThat(e.code())
                                                .isEqualTo(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.code()));
                        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
                    });
        }
    }
}
