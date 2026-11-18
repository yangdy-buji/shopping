package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.Parcel;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.api.NotificationKind;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallMapper;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * EasyPost 打单熔断：打开时不再买面单、半开恢复、结果未知后重试先查已购，绝不重复买。经 ChannelLogisticsService 走完整的先登记后购买。
 *
 * <p>平台 SPI 计划 M3：由 channel-logistics 搬来，用例名与断言不变，只改构造方式——熔断从 {@code ChannelCircuitBreakingLogisticsProvider} 换成运行时按
 * {@code @SpiOperation(breaker = true)} 建的 {@code easypost}（配置 {@code shop.channel.breaker.easypost.*}），提供方从内存桩换成经运行时调用的接入包
 * （{@code target/payment-plugins} 里由正式产物 zip 解压的 {@code logistics-easypost}）加按开关应答的 JDK HttpServer（{@link EasyPostStub}，设了线程池）。
 * 「渠道已买到、回复丢了」由购买返回 504 模拟（迁移前是桩直接抛渠道不可用）；面单常量按包的服务码映射写（USPS + Ground → USPS_GROUND）。
 * 第一个用例里迁移前的桩对 {@code capabilities()} 与 {@code parseWebhook} 返回空，这里换成真实声明与一个签名正确的事件（仍断言「打开时照常通过」）。
 * 所以放在 app：只有 app 同时有运行时与包目录。
 */
class LogisticsCircuitBreakerTest {

    static final CreateShipmentResult BOUGHT = new CreateShipmentResult(
            "shp_1", "USPS", "USPS_GROUND", "TRK1", "http://label", "PDF", null, Money.usd("5.00"));

    @TempDir
    Path tmp;

    EasyPostStub stub;
    final Map<String, OutboundCallRow> calls = new ConcurrentHashMap<>();

    @BeforeEach
    void start() {
        stub = new EasyPostStub();
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    ApplicationContextRunner runtime(Duration openWait) {
        return EasyPostStub.runtime(tmp.resolve("work"), stub.baseUrl(), openWait);
    }

    static ShippingSpiAdapter guarded(SpiInvoker invoker) {
        return new ShippingSpiAdapter("easypost", invoker, EasyPostStub.mappings(), "vsmall.2c");
    }

    ChannelLogisticsService service(LogisticsProvider p) {
        OutboundCallMapper mapper = mock(OutboundCallMapper.class);
        when(mapper.find(anyString(), anyString(), anyString()))
                .thenAnswer(a -> calls.get(a.getArgument(2, String.class)));
        doAnswer(a -> {
                    OutboundCallRow r = new OutboundCallRow();
                    r.providerShipmentId = a.getArgument(5);
                    r.status = a.getArgument(6);
                    calls.put(a.getArgument(3), r);
                    return 1;
                })
                .when(mapper)
                .upsert(any(Long.class), any(), any(), any(), any(), any(), any(), any(), any(), any());
        doAnswer(a -> {
                    OutboundCallRow r = calls.computeIfAbsent(a.getArgument(2), k -> new OutboundCallRow());
                    r.status = a.getArgument(4);
                    r.result = a.getArgument(5);
                    if (a.getArgument(3) != null) {
                        r.providerShipmentId = a.getArgument(3);
                    }
                    return 1;
                })
                .when(mapper)
                .finish(any(), any(), any(), any(), any(), any(), any(), any());
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new ChannelLogisticsService(
                List.of(p), mapper, () -> 1L, new TransactionTemplate(tm), Clock.systemUTC());
    }

    static CreateShipmentCommand cmd(String key) {
        return new CreateShipmentCommand(key, null, "shp_1|rate_1", "PDF", "PKG1");
    }

    static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
        assertThatThrownBy(c)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.code());
    }

    @Test
    void opensAndStopsBuyingButLookupAndTrackingStillPass() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            ShippingSpiAdapter p = guarded(ctx.getBean(SpiInvoker.class));
            stub.down = true;
            for (int i = 0; i < 4; i++) {
                assertUnavailable(() -> p.createShipment(cmd(null)));
            }
            int bought = stub.buys.get();
            int quoted = stub.quotes.get();
            assertUnavailable(() -> p.createShipment(cmd(null)));
            assertUnavailable(() -> p.quote(null));
            assertThat(stub.buys).hasValue(bought);
            assertThat(stub.quotes).hasValue(quoted);
            // 熔断状态：shop_channel_breaker_state{channel="easypost"} = 2（打开）
            assertThat(ctx.getBean(MeterRegistry.class)
                            .get("shop.channel.breaker.state")
                            .tag("channel", "easypost")
                            .gauge()
                            .value())
                    .isEqualTo(2.0);
            // 补偿与低频操作不被挡
            stub.down = false;
            assertThat(p.findPurchased("shp_1")).isEmpty();
            assertThat(p.queryTracking("USPS", "TRK")).isEmpty();
            assertThat(p.voidShipment("shp_1").status()).isEqualTo(VoidStatus.SUBMITTED);
            assertThat(p.downloadLabel(stub.baseUrl() + "/files/l.pdf")).hasSize(1);
            assertThat(p.createHandover(List.of()).providerHandoverId()).isNull();
            p.subscribeTracking("USPS", "TRK");
            assertThat(p.parseWebhook(signedEvent()).kind()).isEqualTo(NotificationKind.IGNORED);
            assertThat(p.code()).isEqualTo("easypost");
            assertThat(p.capabilities().capabilities()).contains(LogisticsCapability.LABEL);
            assertThat(stub.lookups.get() + stub.trackers.get() + stub.voids.get())
                    .isEqualTo(4);
        });
    }

    @Test
    void recoversThroughHalfOpen() {
        runtime(Duration.ofMillis(100)).run(ctx -> {
            ShippingSpiAdapter p = guarded(ctx.getBean(SpiInvoker.class));
            stub.down = true;
            for (int i = 0; i < 4; i++) {
                assertUnavailable(() -> p.createShipment(cmd(null)));
            }
            stub.down = false;
            Thread.sleep(300);
            assertThat(p.createShipment(cmd(null))).isEqualTo(BOUGHT);
            assertThat(p.createShipment(cmd(null))).isEqualTo(BOUGHT);
            stub.down = true;
            // 已关闭：又能走到渠道
            int before = stub.buys.get();
            assertUnavailable(() -> p.createShipment(cmd(null)));
            assertThat(stub.buys).hasValue(before + 1);
        });
    }

    @Test
    void labelRejectionsDoNotOpen() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            ShippingSpiAdapter p = guarded(ctx.getBean(SpiInvoker.class));
            stub.rejects = true;
            for (int i = 0; i < 8; i++) {
                assertThatThrownBy(() -> p.createShipment(cmd(null))).isInstanceOf(BizException.class);
            }
            assertThat(stub.buys).hasValue(8);
        });
    }

    /** 结果未知：渠道已买到但回复超时。打开期间再试被挡；之后重试先查已购，直接返回，不买第二张。 */
    @Test
    void unknownPurchaseIsNeverBoughtTwiceEvenWhileOpen() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            ShippingSpiAdapter p = guarded(ctx.getBean(SpiInvoker.class));
            ChannelLogisticsService service = service(p);
            stub.timeoutAfterBuying = true;
            assertUnavailable(() -> service.createShipment("easypost", cmd("PKG1-K")));
            assertThat(stub.buys).hasValue(1);
            // 把熔断打开（其他包裹也失败）
            stub.purchased = false;
            for (int i = 0; i < 4; i++) {
                assertUnavailable(() -> p.createShipment(cmd(null)));
            }
            stub.timeoutAfterBuying = false;
            stub.purchased = true;
            int buys = stub.buys.get();
            // 同一幂等键重试：打开也能查已购，返回上次买到的面单
            assertThat(service.createShipment("easypost", cmd("PKG1-K"))).isEqualTo(BOUGHT);
            assertThat(stub.buys).hasValue(buys);
            assertThat(stub.lookups).hasValue(1);
        });
    }

    /** 打开时被挡下的购买：登记记 FAILED，抛可重试错误（履约记 PROVIDER_ERROR 进重试），恢复后重新买到恰好 1 张。 */
    @Test
    void rejectedWhileOpenRetriesToExactlyOneLabel() {
        runtime(Duration.ofSeconds(1)).run(ctx -> {
            ShippingSpiAdapter p = guarded(ctx.getBean(SpiInvoker.class));
            ChannelLogisticsService service = service(p);
            stub.down = true;
            for (int i = 0; i < 4; i++) {
                assertUnavailable(() -> p.createShipment(cmd(null)));
            }
            int buys = stub.buys.get();
            assertUnavailable(() -> service.createShipment("easypost", cmd("PKG2-K")));
            assertThat(stub.buys).hasValue(buys);
            stub.down = false;
            Thread.sleep(1500);
            assertThat(service.createShipment("easypost", cmd("PKG2-K"))).isEqualTo(BOUGHT);
            assertThat(stub.buys).hasValue(buys + 1);
        });
    }

    /** 熔断按方法声明：只有比价与购买经过（防重复购买的查已购必须能在打开时发出）。 */
    @Test
    void onlyQuoteAndBuyAreGuarded() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            SpiInvoker invoker = ctx.getBean(SpiInvoker.class);
            ShippingSpiAdapter p = guarded(invoker);
            stub.down = true;
            for (int i = 0; i < 4; i++) {
                assertUnavailable(() -> p.quote(draft()));
            }
            assertThat(stub.quotes).hasValue(4);
            assertThat(invoker.isAccepting(ShippingProvider.class, "easypost", null))
                    .isFalse();
            assertThat(invoker.isAccepting(ShippingProvider.class, "easypost", null, "address"))
                    .isTrue();
            int voids = stub.voids.get();
            int trackers = stub.trackers.get();
            assertUnavailable(() -> p.voidShipment("shp_1"));
            assertUnavailable(() -> p.queryTracking("USPS", "TRK"));
            assertThat(stub.voids).hasValue(voids + 1);
            assertThat(stub.trackers).hasValue(trackers + 1);
        });
    }

    static ShipmentDraft draft() {
        PostalAddress a =
                new PostalAddress("N", null, "1 Main St", null, "Austin", "TX", "78701", "US", null, null, null);
        return new ShipmentDraft(a, a, new Parcel(new BigDecimal("10"), null, null, null, null), null, List.of(), null);
    }

    static LogisticsProvider.WebhookRequest signedEvent() throws Exception {
        byte[] body =
                "{\"id\":\"evt_cb\",\"description\":\"batch.created\",\"result\":{}}".getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("whsec".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = "hmac-sha256-hex=" + HexFormat.of().formatHex(mac.doFinal(body));
        return new LogisticsProvider.WebhookRequest(Map.of("x-hmac-signature", sig), body);
    }
}
