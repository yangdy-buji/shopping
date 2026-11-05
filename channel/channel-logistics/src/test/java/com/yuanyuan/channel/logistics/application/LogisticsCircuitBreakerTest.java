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
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.HandoverResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.VoidResult;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.channel.logistics.domain.PurchaseLookup;
import com.yuanyuan.channel.logistics.infrastructure.ChannelCircuitBreakingLogisticsProvider;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallMapper;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** EasyPost 打单熔断：打开时不再买面单、半开恢复、结果未知后重试先查已购，绝不重复买。经 ChannelLogisticsService 走完整的先登记后购买。 */
class LogisticsCircuitBreakerTest {

    static final CreateShipmentResult BOUGHT =
            new CreateShipmentResult("shp_1", "USPS", "Ground", "TRK1", "http://label", "PDF", null, Money.usd("5.00"));

    /** 可控的供应商桩：记录购买次数；timeoutAfterBuying 模拟“渠道已买到、回复丢了”。 */
    static class StubProvider implements LogisticsProvider, PurchaseLookup {
        final AtomicInteger buys = new AtomicInteger();
        final AtomicInteger lookups = new AtomicInteger();
        volatile boolean down;
        volatile boolean timeoutAfterBuying;
        volatile boolean purchased;
        volatile boolean rejects;

        @Override
        public String code() {
            return "easypost";
        }

        @Override
        public LogisticsCapabilities capabilities() {
            return null;
        }

        @Override
        public List<RateQuote> quote(ShipmentDraft draft) {
            return List.of();
        }

        @Override
        public CreateShipmentResult createShipment(CreateShipmentCommand cmd) {
            buys.incrementAndGet();
            if (rejects) {
                throw new BizException(LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED);
            }
            if (timeoutAfterBuying) {
                purchased = true;
                throw new BizException(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE);
            }
            if (down) {
                throw new BizException(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE);
            }
            purchased = true;
            return BOUGHT;
        }

        @Override
        public Optional<CreateShipmentResult> findPurchased(String providerShipmentId) {
            lookups.incrementAndGet();
            return purchased ? Optional.of(BOUGHT) : Optional.empty();
        }

        @Override
        public byte[] downloadLabel(String labelUrl) {
            return new byte[] {1};
        }

        @Override
        public VoidResult voidShipment(String providerShipmentId) {
            return new VoidResult(VoidStatus.SUBMITTED, null);
        }

        @Override
        public void subscribeTracking(String carrierCode, String trackingNo) {}

        @Override
        public List<TrackingEvent> queryTracking(String carrierCode, String trackingNo) {
            return List.of();
        }

        @Override
        public TrackingNotification parseWebhook(WebhookRequest request) {
            return null;
        }

        @Override
        public HandoverResult createHandover(List<String> providerShipmentIds) {
            return new HandoverResult(null, null);
        }
    }

    final StubProvider stub = new StubProvider();
    final Map<String, OutboundCallRow> calls = new ConcurrentHashMap<>();

    ChannelCircuitBreakingLogisticsProvider guarded(Duration openWait) {
        return new ChannelCircuitBreakingLogisticsProvider(
                stub,
                ChannelCircuitBreakingLogisticsProvider.breaker(
                        new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, openWait, 2), null));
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
        ChannelCircuitBreakingLogisticsProvider p = guarded(Duration.ofMinutes(5));
        stub.down = true;
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> p.createShipment(cmd(null)));
        }
        int bought = stub.buys.get();
        assertUnavailable(() -> p.createShipment(cmd(null)));
        assertUnavailable(() -> p.quote(null));
        assertThat(stub.buys).hasValue(bought);
        // 补偿与低频操作不被挡
        assertThat(p.findPurchased("shp_1")).isEmpty();
        assertThat(p.queryTracking("USPS", "TRK")).isEmpty();
        assertThat(p.voidShipment("shp_1").status()).isEqualTo(VoidStatus.SUBMITTED);
        assertThat(p.downloadLabel("http://l")).hasSize(1);
        assertThat(p.createHandover(List.of()).providerHandoverId()).isNull();
        p.subscribeTracking("USPS", "TRK");
        assertThat(p.parseWebhook(null)).isNull();
        assertThat(p.code()).isEqualTo("easypost");
        assertThat(p.capabilities()).isNull();
    }

    @Test
    void recoversThroughHalfOpen() throws Exception {
        ChannelCircuitBreakingLogisticsProvider p = guarded(Duration.ofMillis(100));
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
    }

    @Test
    void labelRejectionsDoNotOpen() {
        ChannelCircuitBreakingLogisticsProvider p = guarded(Duration.ofMinutes(5));
        stub.rejects = true;
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> p.createShipment(cmd(null))).isInstanceOf(BizException.class);
        }
        assertThat(stub.buys).hasValue(8);
    }

    /** 结果未知：渠道已买到但回复超时。打开期间再试被挡；之后重试先查已购，直接返回，不买第二张。 */
    @Test
    void unknownPurchaseIsNeverBoughtTwiceEvenWhileOpen() {
        ChannelCircuitBreakingLogisticsProvider p = guarded(Duration.ofMinutes(5));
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
    }

    /** 打开时被挡下的购买：登记记 FAILED，抛可重试错误（履约记 PROVIDER_ERROR 进重试），恢复后重新买到恰好 1 张。 */
    @Test
    void rejectedWhileOpenRetriesToExactlyOneLabel() throws Exception {
        ChannelCircuitBreakingLogisticsProvider p = guarded(Duration.ofSeconds(1));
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
    }
}
