package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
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
import com.yuanyuan.payment.infrastructure.RefundExceptionMapper;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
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
    final RefundExceptionMapper exceptionRows = mock(RefundExceptionMapper.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final List<Object> published = new ArrayList<>();
    final SplitPayments splits = mock(SplitPayments.class);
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
        engine = new RefundEngine(
                s, orders, txns, refunds, channels, new RefundExceptions(s, exceptionRows, meters), splits);
        when(exceptionRows.insertIgnore(any())).thenReturn(1);

        RefundAttemptRow a = new RefundAttemptRow();
        a.attemptNo = "RA1";
        a.refundNo = "RF1";
        a.status = "PROCESSING";
        a.createdAt = LocalDateTime.parse("2026-11-23T10:00:00"); // 刚建立（在重发期限内）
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
        // 第 1 次重发安排在 1 分钟后
        verify(refunds)
                .scheduleRetry(
                        eq("RA1"),
                        eq(1),
                        eq(LocalDateTime.parse("2026-11-23T10:01:00")),
                        eq(LocalDateTime.parse("2026-11-23T10:00:00")));
    }

    /** review 跟进 B（变更 iteration-4 #184）：限流与鉴权失败同为暂时性错误，退避重发，不释放预留、不发 RefundFailed。 */
    @Test
    void rateLimitAndAuthFailureBackOffInsteadOfFailing() {
        RefundAttemptRow a = refunds.findAttempt("RA1");
        a.retryCount = 3;
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED));
        engine.submit("RA1");
        verify(refunds).scheduleRetry(eq("RA1"), eq(4), eq(LocalDateTime.parse("2026-11-23T10:08:00")), any());
        org.mockito.Mockito.doThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED))
                .when(channels)
                .refund(any());
        engine.submit("RA1");
        verify(refunds, never()).finishAttempt(anyString(), anyString(), any(), anyBoolean(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
    }

    /** 变更 iteration-5 #825：接入包不可用（包没加载 / 被停用）不是退款失败，退避重发，不释放预留、不发 RefundFailed。 */
    @Test
    void providerPackageUnavailableBacksOffInsteadOfFailing() {
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN));
        engine.submit("RA1");
        verify(refunds).scheduleRetry(eq("RA1"), eq(1), eq(LocalDateTime.parse("2026-11-23T10:01:00")), any());
        verify(refunds, never()).finishAttempt(anyString(), anyString(), any(), anyBoolean(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
    }

    /** 变更 iteration-5 #831：同一业务幂等键再次请求但金额不同，仍返回原退款单，记指标（实际退的是第一次的数，需人工核对）。 */
    @Test
    void sameBizKeyWithADifferentAmountReturnsTheOriginalAndCounts() {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        io.micrometer.core.instrument.Metrics.addRegistry(registry);
        try {
            RefundOrderRow existing = new RefundOrderRow();
            existing.refundNo = "RF9";
            existing.bizType = "AFTERSALE";
            existing.bizNo = "AS9";
            existing.txnNo = "TXN1";
            existing.amount = new BigDecimal("10.00");
            existing.currency = "USD";
            when(refunds.findByBiz("AFTERSALE", "AS9")).thenReturn(existing);

            // 金额相同：不计数
            assertThat(engine.create(
                                    com.yuanyuan.payment.api.RefundBizType.AFTERSALE,
                                    "AS9",
                                    "P1",
                                    "TXN1",
                                    Money.usd("10.00"),
                                    "r")
                            .refund())
                    .isSameAs(existing);
            assertThat(registry.find("shop.payment.refund.idempotent_mismatch").counter())
                    .isNull();
            // 金额不同：仍返回原单，计数 1
            RefundEngine.Created again = engine.create(
                    com.yuanyuan.payment.api.RefundBizType.AFTERSALE, "AS9", "P1", "TXN1", Money.usd("12.00"), "r");
            assertThat(again.refund()).isSameAs(existing);
            assertThat(again.attemptNo()).isNull();
            assertThat(registry.get("shop.payment.refund.idempotent_mismatch")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        } finally {
            io.micrometer.core.instrument.Metrics.removeRegistry(registry);
        }
    }

    @Test
    void backoffDoublesUpToOneHourAndTotalStaysWellUnderTheIdempotencyKeyLifetime() {
        assertThat(RefundEngine.backoff(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(RefundEngine.backoff(2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(RefundEngine.backoff(6)).isEqualTo(Duration.ofMinutes(32));
        assertThat(RefundEngine.backoff(7)).isEqualTo(Duration.ofHours(1));
        assertThat(RefundEngine.backoff(64)).isEqualTo(Duration.ofHours(1));
        Duration total = Duration.ZERO;
        for (int n = 1; n <= RefundEngine.MAX_AUTO_RETRIES; n++) {
            total = total.plus(RefundEngine.backoff(n));
        }
        // Stripe 幂等键 24 小时有效：全部自动重发须在此之前结束
        assertThat(total).isLessThan(Duration.ofHours(12));
    }

    @Test
    void retriesExhaustedOpensManualExceptionAndKeepsReservation() {
        RefundAttemptRow a = refunds.findAttempt("RA1");
        a.retryCount = RefundEngine.MAX_AUTO_RETRIES;
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        engine.submit("RA1");
        verify(exceptionRows)
                .insertIgnore(argThat(e -> e.type.equals("RETRY_EXHAUSTED")
                        && e.refundNo.equals("RF1")
                        && e.attemptNo.equals("RA1")
                        && e.failCode.equals("CHANNEL_PAYMENT_UNAVAILABLE")));
        verify(refunds, never()).scheduleRetry(anyString(), anyInt(), any(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "RETRY_EXHAUSTED")
                        .count())
                .isEqualTo(1.0);
    }

    /**
     * 渠道幂等窗口（review 2026-12-21 S3）：同一 attemptNo 作幂等键，Stripe 只在首次请求后 24 小时内认作同一请求。
     * 尝试建立超过 23 小时的不再自动重发（人工 RESUBMIT 后的退避重发也走这里），转人工核对渠道后台；不到 23 小时照常重发。
     */
    @Test
    void attemptOlderThanTheIdempotencyWindowIsNotResentAndGoesToManualHandling() {
        RefundAttemptRow a = refunds.findAttempt("RA1");
        a.createdAt = LocalDateTime.parse("2026-11-22T10:59:00"); // 23 小时 1 分钟前
        a.retryCount = 3;
        engine.submit("RA1");
        verify(channels, never()).refund(any());
        verify(exceptionRows)
                .insertIgnore(argThat(e -> e.type.equals("RETRY_EXHAUSTED")
                        && e.attemptNo.equals("RA1")
                        && e.failCode.equals(RefundEngine.IDEMPOTENCY_WINDOW_EXPIRED)));
        verify(refunds, never()).scheduleRetry(anyString(), anyInt(), any(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();

        a.createdAt = LocalDateTime.parse("2026-11-22T11:01:00"); // 22 小时 59 分钟前
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        engine.submit("RA1");
        verify(channels).refund(any());
    }

    /** charge_already_refunded：钱已退出，不能当失败释放可退额度（否则可再退一次），转人工核对。 */
    @Test
    void channelAlreadyRefundedDoesNotReleaseTheRefundableBalance() {
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED));
        engine.submit("RA1");
        verify(exceptionRows).insertIgnore(argThat(e -> e.type.equals("CHANNEL_ALREADY_REFUNDED")));
        verify(refunds, never()).finishAttempt(anyString(), anyString(), any(), anyBoolean(), any());
        verify(refunds, never()).finishOrder(anyString(), anyString(), any(), any());
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
        // 重放（同一退款单同一类型已登记）：不重复计数
        when(exceptionRows.insertIgnore(any())).thenReturn(0);
        engine.submit("RA1");
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "CHANNEL_ALREADY_REFUNDED")
                        .count())
                .isEqualTo(1.0);
    }

    /** 已处理的同类待办再次发生：重新打开并计数；已是 OPEN（重放）不计数；成功后又失败不重新打开。 */
    @Test
    void resolvedExceptionIsReopenedWhenTheSameProblemHappensAgain() {
        when(exceptionRows.insertIgnore(any())).thenReturn(0);
        when(exceptionRows.reopen(eq("RF1"), eq("CHANNEL_ALREADY_REFUNDED"), eq("RA1"), any(), any()))
                .thenReturn(1);
        when(channels.refund(any())).thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED));
        engine.submit("RA1");
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "CHANNEL_ALREADY_REFUNDED")
                        .count())
                .isEqualTo(1.0);
        when(exceptionRows.reopen(any(), any(), any(), any(), any())).thenReturn(0);
        engine.submit("RA1");
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "CHANNEL_ALREADY_REFUNDED")
                        .count())
                .isEqualTo(1.0);

        RefundAttemptRow done = refunds.findAttempt("RA1");
        done.status = "SUCCEEDED";
        engine.apply("RA1", "re_1", RefundChannelStatus.FAILED, "expired_or_canceled_card");
        verify(exceptionRows, never()).reopen(any(), eq("FAILED_AFTER_SUCCEEDED"), any(), any(), any());
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "FAILED_AFTER_SUCCEEDED")
                        .count())
                .isZero();
    }

    @Test
    void channelResultClosesWaitingExceptions() {
        when(refunds.finishAttempt(eq("RA1"), eq("SUCCEEDED"), any(), anyBoolean(), any()))
                .thenReturn(1);
        engine.apply("RA1", "re_1", RefundChannelStatus.SUCCEEDED, null);
        verify(exceptionRows).autoResolve(eq("RF1"), any());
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
        // 登记退款异常待办（后台可见、告警），不自动冲回
        verify(exceptionRows)
                .insertIgnore(argThat(e -> e.type.equals("FAILED_AFTER_SUCCEEDED")
                        && e.failCode.equals("charge_for_pending_refund_disputed")));
        assertThat(meters.counter(RefundExceptions.METRIC, "type", "FAILED_AFTER_SUCCEEDED")
                        .count())
                .isEqualTo(1.0);
    }

    /** 成功与失败并发：加锁前读到 PROCESSING、锁内成功已提交，失败分支按锁后重读的 SUCCEEDED 登记“成功后转失败”待办。 */
    @Test
    void failedRacingWithSucceededUsesAttemptReadAfterLock() {
        RefundAttemptRow before = new RefundAttemptRow();
        before.attemptNo = "RA1";
        before.refundNo = "RF1";
        before.status = "PROCESSING";
        RefundAttemptRow after = new RefundAttemptRow();
        after.attemptNo = "RA1";
        after.refundNo = "RF1";
        after.status = "SUCCEEDED";
        when(refunds.findAttempt("RA1")).thenReturn(before, after);

        engine.apply("RA1", "re_1", RefundChannelStatus.FAILED, "charge_for_pending_refund_disputed");

        verify(exceptionRows).insertIgnore(argThat(e -> e.type.equals("FAILED_AFTER_SUCCEEDED")));
        verify(txns, never()).releaseRefund(anyString(), any(), any());
        assertThat(published).isEmpty();
    }

    /** 合单子单还在分账：不发渠道，按退避重试（iteration-5 #1071）。 */
    @Test
    void splitRefundWaitsWhileSettling() {
        RefundOrderRow r = refunds.findByRefundNo("RF1");
        r.splitNo = "TXN1_01";
        var key = new ChannelPaymentApi.SplitKey("wechatpay-ecommerce", "TXN1", "TXN1_01", "1900000109");
        when(splits.beforeRefund(r)).thenReturn(new SplitPayments.RefundGate(key, "SPLIT_SETTLING"));

        engine.submit("RA1");

        verify(channels, never()).refund(any());
        verify(refunds).scheduleRetry(eq("RA1"), eq(1), any(), any());

        when(splits.beforeRefund(r)).thenReturn(new SplitPayments.RefundGate(key, null));
        when(channels.refund(any()))
                .thenReturn(new ChannelRefundResult(
                        "1900000109/RA1", RefundChannelStatus.PENDING, Money.usd("10.00"), null));
        engine.submit("RA1");
        verify(channels).refund(argThat(c -> key.equals(c.split())));
    }
}
