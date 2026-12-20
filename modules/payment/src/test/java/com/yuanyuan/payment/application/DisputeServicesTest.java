package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.payment.api.PaymentAdminApi;
import com.yuanyuan.payment.application.ChannelEventProcessor.Data;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper.DisputeRow;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 拒付处理与后台的分支（主链路在 app DisputeChainIntegrationTest 经 stripe-mock 与真实各模块覆盖；变更 iteration-4 #40–#44）。 */
class DisputeServicesTest {

    final DisputeMapper disputes = mock(DisputeMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final ChannelEventMapper flows = mock(ChannelEventMapper.class);
    final ChannelPaymentApi channel = mock(ChannelPaymentApi.class);
    final List<Object> published = new ArrayList<>();
    DisputeProcessor processor;
    DisputeAdminService admin;
    DisputeRow row;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC),
                published::add,
                flows,
                tm);
        processor = new DisputeProcessor(s, disputes, txns, orders, flows);
        admin = new DisputeAdminService(s, disputes, txns, channel);

        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        t.amount = new BigDecimal("50.00");
        t.currency = "USD";
        t.channelChargeId = "ch_1";
        t.cardBrand = "visa";
        t.cardLast4 = "4242";
        when(txns.findByChannelPayment("stripe", "pi_1")).thenReturn(t);
        when(txns.findByCharge("stripe", "ch_1")).thenReturn(t);
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        PayOrderRow o = new PayOrderRow();
        o.payNo = "PAY1";
        o.parentOrderNo = "P1";
        when(orders.findByPayNo("PAY1")).thenReturn(o);
        when(flows.insertFlowIgnore(any())).thenReturn(1);
        when(disputes.update(any(), any())).thenReturn(1);

        row = new DisputeRow();
        row.id = 1L;
        row.disputeNo = "DP1";
        row.payNo = "PAY1";
        row.txnNo = "TXN1";
        row.parentOrderNo = "P1";
        row.provider = "stripe";
        row.channelDisputeId = "dp_1";
        row.amount = new BigDecimal("50.00");
        row.currency = "USD";
        row.status = "OPEN";
        row.inquiry = false;
        row.version = 0;
        when(disputes.lock("DP1")).thenReturn(row);
        when(disputes.find("DP1")).thenReturn(row);
        when(disputes.lockByChannel("stripe", "dp_1")).thenReturn(row);
    }

    static Data dispute(String type, String status, List<Data.Funds> funds) {
        return new Data(
                "stripe",
                "evt_" + type + status,
                type,
                "charge.dispute.x",
                null,
                "ch_1",
                null,
                null,
                Money.usd("50.00"),
                null,
                null,
                "dp_1",
                status,
                "fraudulent",
                null,
                null,
                null,
                funds);
    }

    // ---------------------------------------------------------------- 处理器

    @Test
    void unknownTransactionIsRetried() {
        Data d = new Data("stripe", "e", "DISPUTE_OPENED", "x", "pi_x", "ch_x", null, null, null, null, null);
        assertThat(processor.onDispute(d)).isEqualTo(DisputeProcessor.Outcome.TXN_NOT_FOUND);
        assertThat(processor.onEarlyFraudWarning(d)).isEqualTo(DisputeProcessor.Outcome.TXN_NOT_FOUND);
    }

    @Test
    void earlyFraudWarningIsPublishedOnceByWarningId() {
        Data d = new Data(
                "stripe",
                "e1",
                "EARLY_FRAUD_WARNING",
                "radar.early_fraud_warning.created",
                null,
                "ch_1",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "issfr_1",
                "made_with_stolen_card",
                List.of());
        when(disputes.insertWarningIgnore(anyLong(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1, 0);
        assertThat(processor.onEarlyFraudWarning(d)).isEqualTo(DisputeProcessor.Outcome.RECORDED);
        assertThat(processor.onEarlyFraudWarning(d)).isEqualTo(DisputeProcessor.Outcome.DUPLICATE);
        assertThat(published.stream().filter(EarlyFraudWarningReceived.class::isInstance))
                .hasSize(1);
    }

    @Test
    void closedBeforeCreatedWithoutFundsStillBooksLossAndPublishesOnlyClosed() {
        row.inquiry = true; // 新建行
        when(disputes.insertIgnore(any())).thenReturn(1);
        when(disputes.countOpenByTxn("TXN1")).thenReturn(0);
        assertThat(processor.onDispute(dispute("DISPUTE_CLOSED", "lost", List.of())))
                .isEqualTo(DisputeProcessor.Outcome.CLOSED);
        // 只发 DisputeClosed：同事务两个事件的消费顺序不保证，避免 Closed 先处理后 Opened 留下解不掉的暂停
        assertThat(published.stream().filter(DisputeOpened.class::isInstance)).isEmpty();
        assertThat(published.stream().filter(PayFlowRecorded.class::isInstance))
                .singleElement()
                .satisfies(f -> assertThat(((PayFlowRecorded) f).type()).isEqualTo("DISPUTE"));
        DisputeClosed closed = published.stream()
                .filter(DisputeClosed.class::isInstance)
                .map(DisputeClosed.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(closed.outcome()).isEqualTo("LOST");
        verify(txns).addDisputeLost(eq("TXN1"), eq(new BigDecimal("50.00")), any());
        verify(txns).setRefundHold(eq("TXN1"), eq(0), any());
    }

    /** 全局 review 2026-12-19 C-07：先锁交易行，再登记 / 锁拒付行、数进行中的拒付。 */
    @Test
    void locksTheTransactionRowBeforeTouchingDisputes() {
        when(disputes.countOpenByTxn("TXN1")).thenReturn(0);
        processor.onDispute(dispute("DISPUTE_CLOSED", "lost", List.of()));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(txns, disputes);
        order.verify(txns).lockByTxnNo("TXN1");
        order.verify(disputes).insertIgnore(any());
        order.verify(disputes).lockByChannel("stripe", "dp_1");
        order.verify(disputes).countOpenByTxn("TXN1");
        order.verify(txns).setRefundHold(eq("TXN1"), eq(0), any());
    }

    @Test
    void acceptedLossKeepsHoldWhileAnotherDisputeIsOpen() {
        row.acceptApprovedBy = 7L;
        when(disputes.countOpenByTxn("TXN1")).thenReturn(1);
        processor.onDispute(dispute("DISPUTE_CLOSED", "lost", List.of()));
        assertThat(row.status).isEqualTo("ACCEPTED");
        verify(txns, never()).setRefundHold(eq("TXN1"), eq(0), any());
    }

    @Test
    void wonWithoutFundsReversesOnlyWhenWithdrawn() {
        PayFlowRow f = new PayFlowRow();
        f.type = "DISPUTE";
        f.channelRef = "dp_1";
        when(flows.flowsByPayNo("PAY1")).thenReturn(List.of(f));
        processor.onDispute(dispute("DISPUTE_CLOSED", "won", List.of()));
        assertThat(published.stream().filter(PayFlowRecorded.class::isInstance).map(e -> ((PayFlowRecorded) e).type()))
                .containsExactly("DISPUTE_REVERSAL");
        assertThat(row.status).isEqualTo("WON");
    }

    @Test
    void reinstatedWithoutFundsAndFeeRefund() {
        processor.onDispute(dispute("DISPUTE_FUNDS_REINSTATED", "under_review", List.of()));
        processor.onDispute(dispute(
                "DISPUTE_UPDATED",
                "under_review",
                List.of(new Data.Funds("txn_fee_back", Money.usd("0.00"), Money.usd("-15.00")))));
        assertThat(published.stream()
                        .filter(PayFlowRecorded.class::isInstance)
                        .map(e -> ((PayFlowRecorded) e).type() + ":" + ((PayFlowRecorded) e).direction()))
                .containsExactly("DISPUTE_REVERSAL:1", "FEE:1");
        assertThat(row.status).isEqualTo("UNDER_REVIEW");
    }

    /** PayPal 的形态（接入包 disputeFunds）：冻结给金额 0 的占位，不走兜底扣款；结案时扣回记 DISPUTE、争议费记 FEE（余额交易号 = 争议号:fee）。 */
    @Test
    void zeroFundsPlaceholderSkipsTheFallbackAndSettlementBooksLossAndFee() {
        processor.onDispute(dispute(
                "DISPUTE_FUNDS_WITHDRAWN",
                "under_review",
                List.of(new Data.Funds("dp_1:hold", Money.usd("0.00"), Money.usd("0.00")))));
        assertThat(published.stream().filter(PayFlowRecorded.class::isInstance)).isEmpty();

        when(disputes.countOpenByTxn("TXN1")).thenReturn(0);
        processor.onDispute(dispute(
                "DISPUTE_CLOSED",
                "lost",
                List.of(
                        new Data.Funds("dp_1", Money.usd("-50.00"), Money.usd("0.00")),
                        new Data.Funds("dp_1:fee", Money.usd("0.00"), Money.usd("15.00")))));
        assertThat(published.stream()
                        .filter(PayFlowRecorded.class::isInstance)
                        .map(e -> ((PayFlowRecorded) e).type() + ":" + ((PayFlowRecorded) e).direction()))
                .containsExactly("DISPUTE:-1", "FEE:-1");
        assertThat(row.status).isEqualTo("LOST");
    }

    @Test
    void inquiryClosedPublishesNothing() {
        row.inquiry = true;
        processor.onDispute(dispute("DISPUTE_CLOSED", "warning_closed", List.of()));
        assertThat(row.status).isEqualTo("INQUIRY_CLOSED");
        assertThat(published).isEmpty();
    }

    @Test
    void dataRoundTripsDisputeFieldsForRetry() {
        Data d = new Data(
                "stripe",
                "e",
                "DISPUTE_OPENED",
                "charge.dispute.created",
                "pi_1",
                "ch_1",
                null,
                null,
                Money.usd("50.00"),
                null,
                null,
                "dp_1",
                "needs_response",
                "fraudulent",
                Instant.parse("2026-12-30T00:00:00Z"),
                null,
                null,
                List.of(new Data.Funds("txn_1", Money.usd("-50.00"), Money.usd("15.00"))));
        assertThat(Data.fromMap(d.toMap())).isEqualTo(d);
    }

    // ---------------------------------------------------------------- 后台

    @Test
    void evidenceValidationAndSubmitFailure() {
        assertThatThrownBy(() -> DisputeAdminService.validate(Map.of()))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_EVIDENCE_INVALID");
        assertThatThrownBy(() -> DisputeAdminService.validate(Map.of("card_number", "1")))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_EVIDENCE_INVALID");
        assertThatThrownBy(() -> DisputeAdminService.validate(Map.of("uncategorized_text", " ")))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_EVIDENCE_INVALID");
        assertThatThrownBy(() -> DisputeAdminService.validate(Map.of("uncategorized_text", "x".repeat(20001))))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_EVIDENCE_INVALID");
        // 无草稿不能提交
        assertThatThrownBy(() -> admin.submitDisputeEvidence("DP1", 5L))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_EVIDENCE_INVALID");
        // 渠道失败：记 FAILED 提交记录并返回渠道不可用
        row.evidenceDraft = "{\"uncategorized_text\":\"hello\"}";
        when(channel.submitDisputeEvidence(any()))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        assertThatThrownBy(() -> admin.submitDisputeEvidence("DP1", 5L))
                .hasFieldOrPropertyWithValue("code", "PAY_CHANNEL_UNAVAILABLE");
        verify(disputes).insertEvidence(org.mockito.ArgumentMatchers.argThat(e -> "FAILED".equals(e.status)));
        // 已结案不可改
        row.status = "WON";
        assertThatThrownBy(() -> admin.saveDisputeEvidence("DP1", Map.of("uncategorized_text", "x"), 5L))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_STATE");
        assertThatThrownBy(() -> admin.getDispute("DPX")).hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_NOT_FOUND");
    }

    @Test
    void acceptRequiresDifferentReviewerThenCallsChannel() {
        assertThatThrownBy(() -> admin.approveAcceptDispute("DP1", 5L, true))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_REVIEW_REQUIRED");
        admin.requestAcceptDispute("DP1", 5L, "low value");
        assertThatThrownBy(() -> admin.requestAcceptDispute("DP1", 6L, null))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_STATE");
        assertThatThrownBy(() -> admin.approveAcceptDispute("DP1", 5L, true))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_REVIEW_REQUIRED");
        // 复核驳回：撤回发起
        PaymentAdminApi.DisputeView rejected = admin.approveAcceptDispute("DP1", 6L, false);
        assertThat(rejected.acceptPending()).isFalse();
        assertThat(row.acceptedBy).isNull();
        verify(channel, never()).acceptDispute(anyString(), anyString());
        // 重新发起，另一人复核通过 → 渠道接受；渠道失败可再次复核
        admin.requestAcceptDispute("DP1", 5L, null);
        when(channel.acceptDispute("stripe", "dp_1"))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE))
                .thenReturn(new DisputeQueryResult("dp_1", "ch_1", null, "lost", null, null, null, List.of()));
        assertThatThrownBy(() -> admin.approveAcceptDispute("DP1", 6L, true))
                .hasFieldOrPropertyWithValue("code", "PAY_CHANNEL_UNAVAILABLE");
        PaymentAdminApi.DisputeView v = admin.approveAcceptDispute("DP1", 6L, true);
        assertThat(row.acceptApprovedBy).isEqualTo(6L);
        assertThat(v.channelStatus()).isEqualTo("lost");
        // 结案后不能再复核
        row.status = "ACCEPTED";
        assertThatThrownBy(() -> admin.approveAcceptDispute("DP1", 6L, true))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_STATE");
    }

    @Test
    void listUpdateAndDetail() {
        when(disputes.search(eq("OPEN"), eq(null), anyInt(), anyLong())).thenReturn(List.of(row));
        when(disputes.count("OPEN", null)).thenReturn(1L);
        assertThat(admin.listDisputes(new PaymentAdminApi.DisputeQuery("OPEN", " ", new PageQuery(1, 20)))
                        .items())
                .hasSize(1);
        admin.updateDispute(new PaymentAdminApi.UpdateDisputeCommand("DP1", 9L, "call bank", 5L));
        assertThat(row.assigneeId).isEqualTo(9L);
        PaymentAdminApi.DisputeDetailView d = admin.getDispute("DP1");
        assertThat(d.paymentFacts()).containsEntry("cardLast4", "4242").containsEntry("parentOrderNo", "P1");
        assertThat(admin.evidenceFields()).contains("uncategorized_text");
        when(disputes.update(any(), any())).thenReturn(0);
        assertThatThrownBy(() -> admin.updateDispute(new PaymentAdminApi.UpdateDisputeCommand("DP1", null, "x", 5L)))
                .hasFieldOrPropertyWithValue("code", "PAY_DISPUTE_STATE");
    }
}
