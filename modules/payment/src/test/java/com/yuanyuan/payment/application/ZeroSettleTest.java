package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.payment.api.PaymentApi.SettleZeroCommand;
import com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 零元单内部“无需支付”（变更 iteration-5 #781）：只收金额为 0 的令牌、不调渠道、只发一次 PaySucceeded、不写 COLLECT 流水
 * （不发 PayFlowRecorded，账本不会收到空分录）；渠道收银台拒绝 0 元。支付单与尝试用内存表模拟条件更新。
 */
class ZeroSettleTest {

    static final Instant NOW = Instant.parse("2026-11-14T10:00:00Z");
    final PayTokenSigner signer = PayTokenSigner.fromHmacKey("k".repeat(32).getBytes(StandardCharsets.UTF_8));
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final ChannelEventMapper flows = mock(ChannelEventMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final RefundEngine refunds = mock(RefundEngine.class);
    final ChannelRouter router = mock(ChannelRouter.class);
    final List<Object> published = new ArrayList<>();
    final Map<String, PayOrderRow> orderRows = new LinkedHashMap<>();
    final Map<String, PayTransactionRow> txnRows = new LinkedHashMap<>();
    CheckoutPaymentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(100);
        PaySupport s =
                new PaySupport(ids::incrementAndGet, Clock.fixed(NOW, ZoneOffset.UTC), published::add, flows, tm);
        ObjectProvider<PayTokenSigner> signers = mock(ObjectProvider.class);
        when(signers.getObject()).thenReturn(signer);
        PayTokens tokens = new PayTokens(signers, mock(ObjectProvider.class), mock(ObjectProvider.class));
        PayRedis redis = mock(PayRedis.class);
        when(redis.tryLock(anyString(), any(Duration.class))).thenReturn("lock");
        SavedMethodService saved = mock(SavedMethodService.class);
        PaymentResultProcessor results =
                new PaymentResultProcessor(s, orders, txns, refunds, redis, mock(PostPaymentService.class));
        service = new CheckoutPaymentService(
                s,
                orders,
                txns,
                channels,
                results,
                tokens,
                redis,
                saved,
                router,
                new PaymentAttempts(orders, txns, channels, results),
                mock(SplitPayments.class));
        fakeTables();
    }

    private void fakeTables() {
        when(orders.insertIgnore(any())).thenAnswer(a -> {
            PayOrderRow r = a.getArgument(0);
            if (orderRows.values().stream().anyMatch(o -> o.parentOrderNo.equals(r.parentOrderNo))) {
                return 0;
            }
            r.version = 0;
            orderRows.put(r.payNo, r);
            return 1;
        });
        when(orders.findByParent(anyString()))
                .thenAnswer(a -> orderRows.values().stream()
                        .filter(o -> o.parentOrderNo.equals(a.getArgument(0)))
                        .findFirst()
                        .orElse(null));
        when(orders.findByPayNo(anyString())).thenAnswer(a -> orderRows.get(a.<String>getArgument(0)));
        when(orders.lockByPayNo(anyString())).thenAnswer(a -> orderRows.get(a.<String>getArgument(0)));
        when(orders.markPaid(anyLong(), anyInt(), anyString(), any(), any(), any()))
                .thenAnswer(a -> {
                    PayOrderRow o = orderRows.values().stream()
                            .filter(r -> r.id == (long) a.getArgument(0))
                            .findFirst()
                            .orElseThrow();
                    if (!"WAIT_PAY".equals(o.status) || o.version != (int) a.getArgument(1)) {
                        return 0;
                    }
                    o.status = "PAID";
                    o.paidTxnNo = a.getArgument(2);
                    o.paidAmount = a.getArgument(3);
                    o.version++;
                    return 1;
                });
        when(txns.insert(any(PayTransactionRow.class))).thenAnswer(a -> {
            PayTransactionRow t = a.getArgument(0);
            txnRows.put(t.txnNo, t);
            return 1;
        });
        when(txns.listByPayNo(anyString()))
                .thenAnswer(a -> txnRows.values().stream()
                        .filter(t -> t.payNo.equals(a.getArgument(0)))
                        .toList());
        when(txns.findByTxnNo(anyString())).thenAnswer(a -> txnRows.get(a.<String>getArgument(0)));
        when(txns.lockByTxnNo(anyString())).thenAnswer(a -> txnRows.get(a.<String>getArgument(0)));
        when(txns.markSucceeded(anyLong(), anyInt(), any(), any(), any())).thenAnswer(a -> {
            PayTransactionRow t = txnRows.values().stream()
                    .filter(r -> r.id == (long) a.getArgument(0))
                    .findFirst()
                    .orElseThrow();
            if ("SUCCEEDED".equals(t.status)) {
                return 0;
            }
            t.status = "SUCCEEDED";
            t.version++;
            return 1;
        });
    }

    private PayableToken token(String parent, String amount) {
        return signer.signed(new PayableToken(
                parent, PayerType.BUYER, 7L, Money.usd(amount), "NORMAL", NOW.plusSeconds(900), NOW, null));
    }

    private static SettleZeroCommand cmd(PayableToken t) {
        return new SettleZeroCommand("req-1", t, "1.2.3.4", "sess", "self.vsmall.2c");
    }

    @Test
    void zeroOrderIsPaidInternallyWithoutChannelOrCollectFlow() {
        var v = service.settleWithoutCharge(cmd(token("P1", "0.00")));

        assertThat(v.provider()).isEqualTo(CheckoutPaymentService.INTERNAL);
        assertThat(v.amount().isZero()).isTrue();
        PayOrderRow o = orderRows.get(v.payNo());
        assertThat(o.status).isEqualTo("PAID");
        PayTransactionRow t = txnRows.get(o.paidTxnNo);
        assertThat(t.provider).isEqualTo("internal");
        assertThat(t.method).isEqualTo(PaymentMethodType.NONE.name());
        assertThat(t.status).isEqualTo("SUCCEEDED");
        assertThat(t.channelPaymentId).isNull();
        List<PaySucceeded> paid = published.stream()
                .filter(PaySucceeded.class::isInstance)
                .map(PaySucceeded.class::cast)
                .toList();
        assertThat(paid).hasSize(1);
        assertThat(paid.getFirst().method()).isEqualTo("NONE");
        assertThat(paid.getFirst().provider()).isEqualTo("internal");
        assertThat(paid.getFirst().amount().isZero()).isTrue();
        // 不写 COLLECT 流水、不发 PayFlowRecorded（账本不会收到空分录，iteration-4 #287）
        assertThat(published).noneMatch(PayFlowRecorded.class::isInstance);
        verify(flows, never()).insertFlowIgnore(any());
        verifyNoInteractions(channels, refunds);
    }

    @Test
    void repeatedSettleIsIdempotentAndPublishesOnce() {
        var first = service.settleWithoutCharge(cmd(token("P2", "0.00")));
        var again = service.settleWithoutCharge(cmd(token("P2", "0.00")));

        assertThat(again.payNo()).isEqualTo(first.payNo());
        assertThat(again.txnNo()).isEqualTo(first.txnNo());
        assertThat(txnRows).hasSize(1);
        assertThat(published.stream().filter(PaySucceeded.class::isInstance)).hasSize(1);
    }

    @Test
    void positiveAmountIsRejected() {
        assertThatThrownBy(() -> service.settleWithoutCharge(cmd(token("P3", "0.01"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_CAPABILITY_UNSUPPORTED.code());
        assertThat(orderRows).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void closedPayOrderIsNotSettled() {
        PayOrderRow o = new PayOrderRow();
        o.id = 1L;
        o.version = 0;
        o.payNo = "PAY4";
        o.parentOrderNo = "P4";
        o.payerType = "BUYER";
        o.userId = 7L;
        o.status = "CLOSED";
        o.amount = BigDecimal.ZERO;
        o.currency = "USD";
        orderRows.put(o.payNo, o);

        assertThatThrownBy(() -> service.settleWithoutCharge(cmd(token("P4", "0.00"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ORDER_CLOSED.code());
        assertThat(txnRows).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void channelCheckoutRejectsZeroAmountBeforeCallingTheChannel() {
        StartPaymentCommand start = new StartPaymentCommand(
                "req",
                token("P5", "0.00"),
                PaymentMethodType.CARD,
                null,
                false,
                "1.2.3.4",
                "sess",
                "self.vsmall.2c",
                null,
                null,
                null);

        assertThatThrownBy(() -> service.start(start))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ZERO_AMOUNT_NO_CHANNEL.code());
        verifyNoInteractions(channels);
        assertThat(orderRows).isEmpty();
    }

    /** 银行卡最低扣款（变更 iteration-5 #782）：$0.01–$0.49 的卡类不路由、不建支付单、不调渠道；PayPal 不受影响。 */
    @Test
    void cardMethodsBelowFiftyCentsAreRejectedBeforeRouting() {
        for (PaymentMethodType m :
                List.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY)) {
            StartPaymentCommand start = new StartPaymentCommand(
                    "req", token("P6", "0.49"), m, null, false, "1.2.3.4", "sess", "self.vsmall.2c", null, null, null);
            assertThatThrownBy(() -> service.start(start))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM.code());
        }
        // 方法为空按卡处理
        StartPaymentCommand none = new StartPaymentCommand(
                "req", token("P6", "0.01"), null, null, false, "1.2.3.4", "sess", "self.vsmall.2c", null, null, null);
        assertThatThrownBy(() -> service.start(none))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM.code());
        verifyNoInteractions(channels, router);
        assertThat(orderRows).isEmpty();
    }

    @Test
    void payPalBelowFiftyCentsStillRoutes() {
        when(router.route(PaymentMethodType.PAYPAL, Money.usd("0.49"), 7L))
                .thenThrow(new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE));
        StartPaymentCommand start = new StartPaymentCommand(
                "req",
                token("P7", "0.49"),
                PaymentMethodType.PAYPAL,
                null,
                false,
                "1.2.3.4",
                "sess",
                "self.vsmall.2c",
                null,
                null,
                null);
        // 守卫不拦 PayPal：走到路由（这里路由报渠道不可用）
        assertThatThrownBy(() -> service.start(start))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_CHANNEL_UNAVAILABLE.code());
        verify(router).route(PaymentMethodType.PAYPAL, Money.usd("0.49"), 7L);
    }

    @Test
    void cardAtFiftyCentsPassesTheGuard() {
        when(router.route(PaymentMethodType.CARD, Money.usd("0.50"), 7L))
                .thenThrow(new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE));
        StartPaymentCommand start = new StartPaymentCommand(
                "req",
                token("P8", "0.50"),
                PaymentMethodType.CARD,
                null,
                false,
                "1.2.3.4",
                "sess",
                "self.vsmall.2c",
                null,
                null,
                null);
        assertThatThrownBy(() -> service.start(start))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_CHANNEL_UNAVAILABLE.code());
    }

    @Test
    void zeroTxnOnClosedOrderIsIgnoredWithoutRefund() {
        PayOrderRow o = new PayOrderRow();
        o.id = 1L;
        o.version = 0;
        o.payNo = "PAY9";
        o.parentOrderNo = "P9";
        o.status = "CLOSED";
        o.amount = BigDecimal.ZERO;
        o.currency = "USD";
        orderRows.put(o.payNo, o);
        PayTransactionRow t = new PayTransactionRow();
        t.id = 2L;
        t.version = 0;
        t.txnNo = "TXN9";
        t.payNo = "PAY9";
        t.provider = "internal";
        t.method = "NONE";
        t.status = "CREATED";
        t.amount = BigDecimal.ZERO;
        t.currency = "USD";
        txnRows.put(t.txnNo, t);
        PaymentResultProcessor results = new PaymentResultProcessor(
                new PaySupport(() -> 1L, Clock.fixed(NOW, ZoneOffset.UTC), published::add, flows, mockTm()),
                orders,
                txns,
                refunds,
                mock(PayRedis.class),
                mock(PostPaymentService.class));

        assertThat(results.succeed("TXN9", Money.usd("0.00"), null, null))
                .isEqualTo(PaymentResultProcessor.Outcome.IGNORED);
        assertThat(t.status).isEqualTo("CREATED");
        assertThat(published).isEmpty();
        verifyNoInteractions(refunds);
    }

    private static PlatformTransactionManager mockTm() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return tm;
    }
}
