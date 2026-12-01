package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCardChecks;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.CardChecksView;
import com.yuanyuan.payment.domain.CardCheckRules;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 卡校验结果的写入与展示（变更 iteration-5 #805）：成功后的渠道查询顺带写入、失败事件补查（只卡类）、合并后无变化不写库、并发冲突放弃、
 * 写库失败不影响后续步骤；后台视图与拒付举证事实。落库 SQL 由 app PaymentFlowIntegrationTest Order 19 在 MySQL 上覆盖。
 */
class CardChecksRecordingTest {

    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final SavedMethodService saved = mock(SavedMethodService.class);
    PostPaymentService post;
    PayTransactionRow t;

    static final ChannelCardChecks STRIPE_OK = new ChannelCardChecks(
            "MATCH",
            "MATCH",
            "MATCH",
            "line1=pass;postal=pass",
            "MATCH",
            "pass",
            "AUTHENTICATED",
            true,
            "2.2.0",
            "result=authenticated;flow=frictionless",
            "normal",
            12);

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        post = new PostPaymentService(s, txns, orders, channels, saved);
        t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        t.provider = "stripe";
        t.method = "CARD";
        t.channelPaymentId = "pi_1";
        t.channelChargeId = "ch_1";
        t.status = "SUCCEEDED";
        t.amount = new BigDecimal("25.00");
        t.currency = "USD";
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        when(txns.writeCardChecks(any(), any(), any(), any())).thenReturn(1);
    }

    static ChannelPaymentQueryResult query(ChannelStatus status, String charge, ChannelCardChecks checks) {
        return new ChannelPaymentQueryResult(
                "pi_1",
                status,
                Money.usd("25.00"),
                Money.usd("25.00"),
                charge,
                null,
                null,
                null,
                null,
                null,
                null,
                checks);
    }

    @Test
    void succeededPaymentRecordsChecksFromTheSameQuery() {
        when(channels.queryPayment("stripe", "pi_1")).thenReturn(query(ChannelStatus.SUCCEEDED, "ch_1", STRIPE_OK));
        post.afterSucceeded("TXN1");
        ArgumentCaptor<CardCheckRules.Values> v = ArgumentCaptor.forClass(CardCheckRules.Values.class);
        verify(txns).writeCardChecks(eq("TXN1"), v.capture(), isNull(), any(LocalDateTime.class));
        assertThat(v.getValue().charge()).isEqualTo("ch_1");
        assertThat(v.getValue().avs()).isEqualTo("MATCH");
        assertThat(v.getValue().threeDs()).isEqualTo("AUTHENTICATED");
        assertThat(v.getValue().liabilityShift()).isTrue();
        assertThat(v.getValue().riskScore()).isEqualTo(12);
    }

    @Test
    void repeatedOrLessCompleteResultDoesNotWrite() {
        stored(t, "ch_1", STRIPE_OK);
        post.recordCardChecks(t, query(ChannelStatus.SUCCEEDED, "ch_1", STRIPE_OK));
        post.recordCardChecks(
                t,
                query(
                        ChannelStatus.SUCCEEDED,
                        "ch_1",
                        new ChannelCardChecks(
                                "UNCHECKED",
                                null,
                                null,
                                null,
                                "UNCHECKED",
                                null,
                                "NOT_PERFORMED",
                                false,
                                null,
                                null,
                                null,
                                null)));
        verify(txns, never()).writeCardChecks(any(), any(), any(), any());
    }

    @Test
    void noChecksFromTheChannelWritesNothingAndWriteFailureDoesNotStopSavingTheCard() {
        when(channels.queryPayment("stripe", "pi_1")).thenReturn(query(ChannelStatus.SUCCEEDED, "ch_1", null));
        post.afterSucceeded("TXN1");
        verify(txns, never()).writeCardChecks(any(), any(), any(), any());

        t.setupFutureUsage = "ON_SESSION";
        ChannelPaymentQueryResult q = query(ChannelStatus.SUCCEEDED, "ch_1", STRIPE_OK);
        when(channels.queryPayment("stripe", "pi_1")).thenReturn(q);
        when(txns.writeCardChecks(any(), any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        post.afterSucceeded("TXN1");
        verify(saved).saveFromPayment(t, q);
    }

    @Test
    void failedCardAttemptIsQueriedOnlyForCardMethods() {
        t.status = "FAILED";
        ChannelCardChecks declined = new ChannelCardChecks(
                "UNAVAILABLE",
                "UNAVAILABLE",
                "UNAVAILABLE",
                null,
                "NO_MATCH",
                "fail",
                "NOT_PERFORMED",
                false,
                null,
                null,
                "elevated",
                70);
        when(channels.queryPayment("stripe", "pi_1")).thenReturn(query(ChannelStatus.FAILED, "ch_f", declined));
        post.afterFailed("TXN1");
        verify(txns).writeCardChecks(eq("TXN1"), any(), isNull(), any());

        PayTransactionRow paypal = new PayTransactionRow();
        paypal.txnNo = "TXN2";
        paypal.provider = "paypal";
        paypal.method = "PAYPAL";
        paypal.channelPaymentId = "5O19";
        paypal.status = "FAILED";
        when(txns.findByTxnNo("TXN2")).thenReturn(paypal);
        post.afterFailed("TXN2");
        verify(channels, never()).queryPayment("paypal", "5O19");

        // 已成功的尝试不按失败补记（以成功扣款为准）
        t.status = "SUCCEEDED";
        post.afterFailed("TXN1", query(ChannelStatus.FAILED, "ch_f", declined));
        verify(txns).writeCardChecks(eq("TXN1"), any(), any(), any());
    }

    @Test
    void adminViewAndDisputeFactsShowRecordedChecksOnly() {
        assertThat(PaymentOpsAdminService.cardChecks(t)).isNull();
        Map<String, String> none = new LinkedHashMap<>();
        DisputeAdminService.cardCheckFacts(none, t);
        assertThat(none).isEmpty();

        stored(t, "ch_1", STRIPE_OK);
        CardChecksView v = PaymentOpsAdminService.cardChecks(t);
        assertThat(v.avs()).isEqualTo("MATCH");
        assertThat(v.liabilityShift()).isTrue();
        assertThat(v.recordedAt()).isEqualTo(Instant.parse("2026-11-29T09:00:00Z"));
        assertThat(PaymentOpsAdminService.txnRow(t).cardChecks()).isEqualTo(v);

        Map<String, String> facts = new LinkedHashMap<>();
        DisputeAdminService.cardCheckFacts(facts, t);
        assertThat(facts)
                .containsEntry("avsCheck", "MATCH")
                .containsEntry("avsRaw", "line1=pass;postal=pass")
                .containsEntry("cvcCheck", "MATCH")
                .containsEntry("threeDSecure", "AUTHENTICATED")
                .containsEntry("threeDSecureLiabilityShift", "true")
                .containsEntry("threeDSecureVersion", "2.2.0")
                .containsEntry("riskLevel", "normal");
        assertThat(facts.values()).doesNotContainNull();
    }

    static void stored(PayTransactionRow t, String charge, ChannelCardChecks c) {
        t.cardChecksAt = LocalDateTime.of(2026, 11, 29, 9, 0);
        t.cardChecksCharge = charge;
        t.avsCheck = c.avs();
        t.avsLine1Check = c.addressLine();
        t.avsPostalCheck = c.postalCode();
        t.avsRaw = c.avsRaw();
        t.cvcCheck = c.cvc();
        t.cvcRaw = c.cvcRaw();
        t.threeDsResult = c.threeDs();
        t.threeDsLiabilityShift = c.liabilityShift();
        t.threeDsVersion = c.threeDsVersion();
        t.threeDsRaw = c.threeDsRaw();
        t.channelRiskLevel = c.riskLevel();
        t.channelRiskScore = c.riskScore();
    }
}
