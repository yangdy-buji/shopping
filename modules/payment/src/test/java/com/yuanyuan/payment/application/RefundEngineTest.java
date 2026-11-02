package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 退款失败、渠道不可用、渠道状态冲突与处理中分支（成功路径在 PaymentFlowIntegrationTest 中经 stripe-mock 覆盖）。 */
class RefundEngineTest {

    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final RefundMapper refunds = mock(RefundMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final List<Object> published = new ArrayList<>();
    RefundEngine engine;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                published::add,
                mock(ChannelEventMapper.class),
                tm);
        engine = new RefundEngine(s, orders, txns, refunds, channels);

        RefundAttemptRow a = new RefundAttemptRow();
        a.attemptNo = "RA1";
        a.refundNo = "RF1";
        a.status = "PROCESSING";
        when(refunds.findAttempt("RA1")).thenReturn(a);
        RefundOrderRow r = new RefundOrderRow();
        r.refundNo = "RF1";
        r.payNo = "PAY1";
        r.txnNo = "TXN1";
        r.bizType = "AFTERSALE";
        r.bizNo = "AS1";
        r.amount = new BigDecimal("10.00");
        r.currency = "USD";
        r.provider = "stripe";
        when(refunds.findByRefundNo("RF1")).thenReturn(r);
        when(refunds.lockByRefundNo("RF1")).thenReturn(r);
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.channelPaymentId = "pi_1";
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        PayOrderRow o = new PayOrderRow();
        o.payNo = "PAY1";
        o.parentOrderNo = "PO1";
        when(orders.findByPayNo("PAY1")).thenReturn(o);
    }

    @Test
    void permanentFailureReleasesReservationAndPublishesRefundFailed() {
        when(channels.refund(any()))
                .thenReturn(new ChannelRefundResult(
                        "re_1", RefundChannelStatus.FAILED, Money.usd("10.00"), "expired_or_canceled_card"));
        when(refunds.finishAttempt(eq("RA1"), eq("FAILED"), anyString(), anyBoolean(), any()))
                .thenReturn(1);

        engine.submit("RA1");

        verify(refunds).bindAttemptChannelRefund(eq("RA1"), eq("re_1"), any());
        verify(refunds).finishOrder(eq("RF1"), eq("FAILED"), eq("expired_or_canceled_card"), any());
        verify(txns).releaseRefund(eq("TXN1"), eq(new BigDecimal("10.00")), any());
        assertThat(published).singleElement().isInstanceOfSatisfying(RefundFailed.class, e -> {
            assertThat(e.permanent()).isTrue();
            assertThat(e.bizNo()).isEqualTo("AS1");
            assertThat(e.parentOrderNo()).isEqualTo("PO1");
        });
    }

    @Test
    void channelUnavailableKeepsAttemptProcessing() {
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        engine.submit("RA1");
        verify(refunds, never()).finishAttempt(anyString(), anyString(), any(), anyBoolean(), any());
        assertThat(published).isEmpty();
    }

    @Test
    void channelStateConflictFailsAttempt() {
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE));
        when(refunds.finishAttempt(eq("RA1"), eq("FAILED"), anyString(), anyBoolean(), any()))
                .thenReturn(1);
        engine.submit("RA1");
        verify(refunds).finishOrder(eq("RF1"), eq("FAILED"), eq("CHANNEL_PAYMENT_STATE"), any());
        assertThat(published)
                .singleElement()
                .isInstanceOfSatisfying(
                        RefundFailed.class, e -> assertThat(e.permanent()).isFalse());
    }

    @Test
    void pendingWaitsAndQueryAppliesLatest() {
        when(channels.refund(any()))
                .thenReturn(new ChannelRefundResult("re_1", RefundChannelStatus.PENDING, Money.usd("10.00"), null));
        engine.submit("RA1");
        verify(refunds, never()).finishAttempt(anyString(), anyString(), any(), anyBoolean(), any());

        RefundAttemptRow withId = new RefundAttemptRow();
        withId.attemptNo = "RA1";
        withId.refundNo = "RF1";
        withId.status = "PROCESSING";
        withId.channelRefundId = "re_1";
        when(refunds.findAttempt("RA1")).thenReturn(withId);
        when(channels.queryRefund("stripe", "re_1"))
                .thenReturn(new ChannelRefundResult("re_1", RefundChannelStatus.CANCELED, Money.usd("10.00"), null));
        when(refunds.finishAttempt(eq("RA1"), eq("FAILED"), any(), anyBoolean(), any()))
                .thenReturn(1);
        engine.query("RA1");
        verify(txns).releaseRefund(eq("TXN1"), any(), any());

        // 已终结的尝试不再提交或查询
        withId.status = "FAILED";
        engine.submit("RA1");
        engine.query("RA1");
        verify(channels).refund(any());
    }

    @Test
    void reopenFailedRefundReservesAgainAndCreatesNextAttempt() {
        RefundOrderRow r = refunds.lockByRefundNo("RF1");
        r.status = "FAILED";
        when(txns.reserveRefund(eq("TXN1"), eq(new BigDecimal("10.00")), any())).thenReturn(1);
        RefundAttemptRow last = new RefundAttemptRow();
        last.seq = 2;
        when(refunds.latestAttempt("RF1")).thenReturn(last);

        String attempt = engine.reopen("RF1", 9L);

        assertThat(attempt).startsWith("RA");
        verify(refunds).reopenOrder(eq("RF1"), any());
        verify(refunds).insertAttempt(org.mockito.ArgumentMatchers.argThat(a -> a.seq == 3 && a.operatorId == 9L));
    }

    @Test
    void reopenIsIdempotentAndChecksBalanceAndHold() {
        RefundOrderRow r = refunds.lockByRefundNo("RF1");
        r.status = "PROCESSING";
        assertThat(engine.reopen("RF1", 9L)).isNull();
        r.status = "FAILED";
        when(txns.reserveRefund(eq("TXN1"), any(), any())).thenReturn(0);
        txns.findByTxnNo("TXN1").refundHold = true;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> engine.reopen("RF1", 9L))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_ON_HOLD");
        txns.findByTxnNo("TXN1").refundHold = false;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> engine.reopen("RF1", 9L))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEEDED");
        when(refunds.latestAttempt("RF1")).thenReturn(null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> engine.reopen("RF-none", 9L))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_NOT_FOUND");
    }

    @Test
    void failedAfterSucceededChangesNothing() {
        RefundAttemptRow done = refunds.findAttempt("RA1");
        done.status = "SUCCEEDED";
        // finishAttempt 只从 PROCESSING 迁移：影响 0 行（mock 默认），只告警不释放预留、不发事件
        engine.apply("RA1", "re_1", RefundChannelStatus.FAILED, "charge_for_pending_refund_disputed");

        verify(refunds, never()).finishOrder(anyString(), anyString(), any(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
    }
}
