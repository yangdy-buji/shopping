package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.By;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.CancelCommand;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.CancelReason;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Cancelled;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.DispatchCommand;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Dispatched;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Item;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Lookup;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Parcel;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Stop;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.infrastructure.LogisticsInboxMapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.channel.logistics.ChannelInstantDeliveryEvent;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CallbackPort;
import com.yuanyuan.spi.instant.DeliveryPort;
import com.yuanyuan.spi.instant.GeoPoint;
import com.yuanyuan.spi.instant.InstantCancelResult;
import com.yuanyuan.spi.instant.InstantOrder;
import com.yuanyuan.spi.instant.InstantOrderOutcome;
import com.yuanyuan.spi.instant.InstantProvider;
import com.yuanyuan.spi.instant.InstantQuotes;
import com.yuanyuan.spi.instant.InstantStatus;
import com.yuanyuan.spi.runtime.ProviderCall;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 即时配送的平台侧（cn-#170）：渠道结果转成不抛异常的枚举；推送验签后去重、落收件箱、发事件。 */
class InstantDeliveryServiceTest {

    private static final Currency CNY = Currency.getInstance("CNY");
    private static final Instant NOW = Instant.parse("2027-01-01T04:00:00Z");

    private final InstantProvider provider = mock(InstantProvider.class);
    private final DeliveryPort deliveries = mock(DeliveryPort.class);
    private final SpiInvoker invoker = mock(SpiInvoker.class);
    private SpiException failure;
    private InstantDeliveryService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ProviderCall<InstantProvider> call = mock(ProviderCall.class, RETURNS_SELF);
        doAnswer(a -> {
                    if (failure != null) {
                        throw failure;
                    }
                    return ((BiFunction<InstantProvider, CallContext, Object>) a.getArgument(0)).apply(provider, null);
                })
                .when(call)
                .call(any(BiFunction.class));
        when(invoker.provider(eq(InstantProvider.class), any())).thenReturn(call);
        when(provider.descriptor()).thenReturn(new ProviderDescriptor("kdniao-instant", "x", "1.0", Set.of()));
        when(provider.deliveries()).thenReturn(deliveries);
        service = new InstantDeliveryService(invoker, "vsshop.2c");
    }

    private static Stop stop(String name) {
        return new Stop(
                new PostalAddress(
                        name,
                        null,
                        "测试路 1 号",
                        null,
                        "杭州市",
                        "浙江省",
                        null,
                        "CN",
                        "13900000000",
                        null,
                        null,
                        "余杭区",
                        "330110"),
                new BigDecimal("120.01"),
                new BigDecimal("30.28"));
    }

    private static DispatchCommand command(String no) {
        return new DispatchCommand(
                no,
                new Parcel(
                        stop("门店"),
                        stop("买家"),
                        List.of(new Item("收纳盒", 1, Money.of("19.90", CNY))),
                        BigDecimal.ONE,
                        null,
                        null),
                "SF_INTRA_CITY",
                null,
                null,
                null);
    }

    @Test
    void dispatchResultsSaySafelyWhetherARiderMayBeOnTheWay() {
        when(deliveries.create(any(), any()))
                .thenReturn(new InstantOrderOutcome.Created("K1"))
                .thenReturn(new InstantOrderOutcome.Rejected("INSUFFICIENT_BALANCE", "余额不足"));
        assertThat(service.dispatch(command("D1")))
                .isEqualTo(new Dispatched(Dispatched.Result.ACCEPTED, "kdniao-instant", "K1", null, null));
        assertThat(service.dispatch(command("D1")).reason()).isEqualTo("INSUFFICIENT_BALANCE");

        Map.of(
                        SpiException.notSent("breaker open"), Dispatched.Result.RETRY,
                        SpiException.authFailed("x"), Dispatched.Result.RETRY,
                        SpiException.retryable("x"), Dispatched.Result.UNKNOWN,
                        SpiException.unknownOutcome("x", null), Dispatched.Result.UNKNOWN,
                        SpiException.unsupported("x"), Dispatched.Result.UNSUPPORTED,
                        SpiException.invalidRequest("x"), Dispatched.Result.REJECTED)
                .forEach((e, expected) -> {
                    failure = e;
                    assertThat(service.dispatch(command("D1")).result())
                            .as("%s notSent=%s", e.kind(), e.notSent())
                            .isEqualTo(expected);
                });
    }

    @Test
    void invalidCommandsNeverReachTheProvider() {
        Dispatched d = service.dispatch(command("配送 1"));
        assertThat(d.result()).isEqualTo(Dispatched.Result.REJECTED);
        assertThat(d.reason()).isEqualTo(InstantDeliveryService.REQUEST_INVALID);
        var noPoint = new Parcel(
                new Stop(stop("门店").address(), null, null),
                stop("买家"),
                List.of(new Item("收纳盒", 1, Money.of("19.90", CNY))),
                BigDecimal.ONE,
                null,
                null);
        assertThat(service.quote(noPoint, List.of()).unavailable().getFirst().reason())
                .isEqualTo(InstantDeliveryService.REQUEST_INVALID);
        verify(invoker, never()).provider(any(), any());
    }

    @Test
    void quotesSeparateNoCourierFromAChannelOutage() {
        when(deliveries.quote(any(), any()))
                .thenReturn(new InstantQuotes(
                        List.of(new InstantQuotes.Quote("SF_INTRA_CITY", Money.of("12.50", CNY), 2300, "P1")),
                        List.of(new InstantQuotes.Unavailable("SHANSONG", "OUT_OF_RANGE"))));
        var q = service.quote(command("D1").parcel(), List.of());
        assertThat(q.available()).isTrue();
        assertThat(q.quotes().getFirst().price()).isEqualTo(Money.of("12.50", CNY));
        assertThat(q.unavailable().getFirst().reason()).isEqualTo("OUT_OF_RANGE");
        failure = SpiException.retryable("x");
        assertThat(service.quote(command("D1").parcel(), List.of()).available()).isFalse();
    }

    @Test
    void cancelAndQueryDoNotThrow() {
        var cancel = new CancelCommand("K1", By.BUYER, CancelReason.NO_RIDER, null);
        when(deliveries.cancel(any(), any()))
                .thenReturn(new InstantCancelResult(true, Money.of("2.00", CNY), null))
                .thenReturn(new InstantCancelResult(false, null, "TOO_LATE"));
        when(deliveries.previewCancel(any(), any())).thenReturn(new InstantCancelResult(true, null, null));
        assertThat(service.cancel(cancel))
                .isEqualTo(new Cancelled(Cancelled.Result.CANCELLED, Money.of("2.00", CNY), null));
        assertThat(service.cancel(cancel).result()).isEqualTo(Cancelled.Result.REFUSED);
        assertThat(service.previewCancel(cancel).result()).isEqualTo(Cancelled.Result.CANCELLED);

        var rider = new InstantOrder.Rider(
                "骑手", "13700000000", new GeoPoint(new BigDecimal("120.01"), new BigDecimal("30.28")));
        when(deliveries.query(any(), any()))
                .thenReturn(Optional.of(new InstantOrder(
                        "K1", "D1", InstantStatus.ACCEPTED, "SF_INTRA_CITY", rider, null, null, null, null)))
                .thenReturn(Optional.empty());
        Lookup found = service.query("K1");
        assertThat(found.delivery().status()).isEqualTo("ACCEPTED");
        assertThat(found.delivery().rider().phone()).isEqualTo("13700000000");
        assertThat(found.toString()).doesNotContain("13700000000");
        assertThat(service.query("K1").found()).isEqualTo(Lookup.Found.NOT_FOUND);

        failure = SpiException.unknownOutcome("x", null);
        assertThat(service.cancel(cancel).result()).isEqualTo(Cancelled.Result.UNKNOWN);
        assertThat(service.query("K1").found()).isEqualTo(Lookup.Found.RETRY);
        failure = SpiException.unsupported("x");
        assertThat(service.cancel(cancel).result()).isEqualTo(Cancelled.Result.UNSUPPORTED);
        assertThat(service.query("K1").found()).isEqualTo(Lookup.Found.UNSUPPORTED);
        assertThat(service.ready()).isFalse();
    }

    // ---------------------------------------------------------------- 推送

    private final LogisticsInboxMapper inbox = mock(LogisticsInboxMapper.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

    private InstantWebhookService webhooks(CallbackPort port) {
        when(provider.callbacks()).thenReturn(Optional.of(port));
        SecretCipher cipher = mock(SecretCipher.class);
        when(cipher.encrypt(any(byte[].class))).thenReturn(new byte[] {1});
        return new InstantWebhookService(
                invoker,
                "vsshop.2c",
                inbox,
                publisher,
                cipher,
                mock(IdGenerator.class),
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CallbackPort.Parsed parsed(InstantOrder order) {
        return new CallbackPort.Parsed(
                List.of(new CallbackPort.Notice("E1", "500", NOW.minusSeconds(5), order)), "{}", "application/json");
    }

    @Test
    void pushesArePublishedOnceWithoutRiderData() {
        var order = new InstantOrder(
                "K1",
                "D1",
                InstantStatus.CANCELLED,
                null,
                new InstantOrder.Rider("骑手", "13700000000", null),
                null,
                Money.of("2.00", CNY),
                "NO_COURIER",
                "说明 13700000000");
        when(inbox.insertIgnore(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1)
                .thenReturn(0);
        InstantWebhookService s = webhooks((ctx, h, b) -> parsed(order));
        var ack = s.receive("kdniao-instant", "kdniao-instant-main", Map.of(), new byte[] {2});
        assertThat(ack.status()).isEqualTo("PUBLISHED");
        assertThat(ack.responseBody()).isEqualTo("{}");
        assertThat(s.receive("kdniao-instant", "kdniao-instant-main", Map.of(), new byte[] {2})
                        .status())
                .isEqualTo("DUPLICATE");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher, times(1)).publishEvent(event.capture());
        var e = (ChannelInstantDeliveryEvent) event.getValue();
        assertThat(e.bizNo()).isEqualTo("D1");
        assertThat(e.status()).isEqualTo("CANCELLED");
        assertThat(e.statusAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(e.toString()).doesNotContain("13700000000", "骑手");
    }

    @Test
    void unrelatedAndForgedPushesPublishNothing() {
        when(inbox.insertIgnore(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        assertThat(webhooks((ctx, h, b) -> parsed(null))
                        .receive("kdniao-instant", "c", Map.of(), new byte[0])
                        .status())
                .isEqualTo("IGNORED");
        InstantWebhookService forged = webhooks((ctx, h, b) -> {
            throw SpiException.invalidRequest("CALLBACK_SIGNATURE_INVALID", "x");
        });
        assertThatThrownBy(() -> forged.receive("kdniao-instant", "c", Map.of(), new byte[0]))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code())
                                .isEqualTo(LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID.code()));
        verify(publisher, never()).publishEvent(any(Object.class));
    }
}
