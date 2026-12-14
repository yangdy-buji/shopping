package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.ChannelEventRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 兜底任务的逐条容错与“仍处理中刷新 updated_at”（回归：一条毒丸中断整批 / 最老的一批反复查询饿死较新的尝试）。 */
class PaymentCompensationTest {

    static final LocalDateTime BEFORE = LocalDateTime.of(2026, 11, 23, 9, 50);

    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final RefundMapper refunds = mock(RefundMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final PaymentResultProcessor results = mock(PaymentResultProcessor.class);
    final RefundEngine refundEngine = mock(RefundEngine.class);
    final ChannelEventMapper events = mock(ChannelEventMapper.class);
    PaySupport s;
    PaymentCompensation comp;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                events,
                tm);
        ChannelEventProcessor processor = new ChannelEventProcessor(
                s, events, txns, refunds, results, refundEngine, mock(DisputeProcessor.class));
        ProviderRouteMapper routes = mock(ProviderRouteMapper.class);
        when(routes.enabled()).thenReturn(List.of());
        comp = new PaymentCompensation(
                s, txns, refunds, channels, results, refundEngine, processor, new ChannelRouter(routes, channels, s));
    }

    static PayTransactionRow txn(long id, String txnNo) {
        PayTransactionRow t = new PayTransactionRow();
        t.id = id;
        t.txnNo = txnNo;
        t.provider = "stripe";
        t.channelPaymentId = "pi_" + txnNo;
        t.status = "PROCESSING";
        return t;
    }

    @Test
    void staleTxnQueryContinuesAfterUnexpectedFailure() {
        when(txns.findStale(BEFORE, PaymentCompensation.BATCH)).thenReturn(List.of(txn(1, "T1"), txn(2, "T2")));
        when(channels.queryPayment("stripe", "pi_T1")).thenThrow(new IllegalStateException("broken row"));
        ChannelPaymentQueryResult q = mock(ChannelPaymentQueryResult.class);
        when(channels.queryPayment("stripe", "pi_T2")).thenReturn(q);
        when(results.apply("T2", q)).thenReturn(PaymentResultProcessor.Outcome.PAID);

        assertThat(comp.queryStaleTxns(BEFORE)).isEqualTo(2);

        verify(results).apply("T2", q);
        verify(txns, never()).touchProcessing(anyLong(), any());
    }

    @Test
    void stillProcessingTxnIsMovedToTheBackOfTheQueue() {
        when(txns.findStale(BEFORE, PaymentCompensation.BATCH)).thenReturn(List.of(txn(7, "T7")));
        ChannelPaymentQueryResult q = mock(ChannelPaymentQueryResult.class);
        when(channels.queryPayment("stripe", "pi_T7")).thenReturn(q);
        when(results.apply("T7", q)).thenReturn(PaymentResultProcessor.Outcome.IGNORED);

        comp.queryStaleTxns(BEFORE);

        verify(txns).touchProcessing(eq(7L), eq(LocalDateTime.of(2026, 11, 23, 10, 0)));
    }

    @Test
    void staleRefundQueryContinuesAfterUnexpectedFailure() {
        RefundAttemptRow a1 = new RefundAttemptRow();
        a1.attemptNo = "RA1";
        RefundAttemptRow a2 = new RefundAttemptRow();
        a2.attemptNo = "RA2";
        a2.channelRefundId = "re_2";
        when(refunds.findStaleAttempts(any(), any(), any(), anyInt())).thenReturn(List.of(a1, a2));
        doThrow(new IllegalStateException("broken row")).when(refundEngine).submit("RA1");

        assertThat(comp.queryStaleRefunds(BEFORE, BEFORE)).isEqualTo(2);

        verify(refundEngine).query("RA2");
    }

    /** 补拉遍历每个就绪的渠道（迭代 5 切片 5E）：未配置的跳过，一个渠道不可用不影响另一个。 */
    @Test
    void backfillVisitsEveryReadyProviderAndToleratesOneFailing() {
        when(channels.isReady("stripe")).thenReturn(true);
        when(channels.isReady("paypal")).thenReturn(true);
        when(channels.listEvents(eq("stripe"), any()))
                .thenThrow(new com.yuanyuan.common.BizException(
                        com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        when(channels.listEvents(eq("paypal"), any())).thenReturn(List.of());

        assertThat(comp.backfill(java.time.Duration.ofHours(2))).isZero();

        verify(channels).listEvents(eq("paypal"), any());
        when(channels.isReady("paypal")).thenReturn(false);
        comp.backfill(java.time.Duration.ofHours(2));
        verify(channels).listEvents(eq("paypal"), any());
    }

    @Test
    void unreadableEventPayloadIsMarkedFailedAndTheBatchContinues() {
        ChannelEventRow bad = new ChannelEventRow();
        bad.id = 11L;
        bad.eventId = "evt_bad";
        bad.payload = "not json";
        ChannelEventRow good = new ChannelEventRow();
        good.id = 12L;
        good.eventId = "evt_good";
        good.payload = "{\"provider\":\"stripe\",\"eventId\":\"evt_good\",\"type\":\"PAYMENT_METHOD_UPDATED\"}";
        when(events.findRetryable(eq(ChannelEventProcessor.MAX_RETRY), any(), anyInt()))
                .thenReturn(List.of(bad, good));

        assertThat(comp.retryEvents()).isEqualTo(2);

        verify(events).markProcessed(eq(11L), eq("FAILED"), eq("payload unreadable"), eq(1), any());
        verify(events).markProcessed(eq(12L), eq("IGNORED"), eq("not handled"), eq(1), any());
    }

    /** M1：查询后仍处理中、创建早于告警阈值的退款交给退款引擎登记“处理中过久”；没到阈值的、两参重载都不登记。 */
    @Test
    void oldPendingRefundsAreFlaggedAfterTheQuery() {
        LocalDateTime alertBefore = LocalDateTime.of(2026, 11, 16, 10, 0);
        RefundAttemptRow old = new RefundAttemptRow();
        old.attemptNo = "RA_OLD";
        old.channelRefundId = "re_old";
        old.createdAt = alertBefore.minusDays(1);
        RefundAttemptRow young = new RefundAttemptRow();
        young.attemptNo = "RA_NEW";
        young.channelRefundId = "re_new";
        young.createdAt = alertBefore.plusDays(1);
        when(refunds.findStaleAttempts(any(), any(), any(), anyInt())).thenReturn(List.of(old, young));

        comp.queryStaleRefunds(BEFORE, BEFORE, alertBefore, "PENDING_OVER_7D");

        verify(refundEngine).query("RA_OLD");
        verify(refundEngine).flagIfPendingTooLong("RA_OLD", alertBefore, "PENDING_OVER_7D");
        verify(refundEngine, never()).flagIfPendingTooLong(eq("RA_NEW"), any(), any());

        comp.queryStaleRefunds(BEFORE, BEFORE);
        verify(refundEngine).flagIfPendingTooLong(any(), any(), any());
    }
}
