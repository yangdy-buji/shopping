package com.yuanyuan.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.Posting;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.trade.api.DisputeLossQueryApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 拒付分录（资金与结算 §5 示例：实付 109.59、税 7.60、拒付费 15.00；变更 iteration-4 #47）。 */
class DisputeLedgerTest {

    final RecognitionMapper mapper = mock(RecognitionMapper.class);
    final LedgerService ledger = mock(LedgerService.class);
    final DisputeLossQueryApi disputeLoss = mock(DisputeLossQueryApi.class);
    final DisputeLedgerListener listener = new DisputeLedgerListener(
            ledger, mapper, disputeLoss, java.time.Clock.systemUTC(), mock(ClearingService.class));

    static PayFlowRecorded flow(String type, int direction, String amount, String refBizType) {
        return new PayFlowRecorded(
                "e-" + type + direction,
                "FL1",
                Instant.EPOCH,
                "FL1",
                type,
                direction,
                Money.usd(amount),
                "stripe",
                "dp_1",
                "txn_1",
                "PAY1",
                "PO1",
                refBizType,
                "DP1",
                "self.vsmall.2c");
    }

    static RecognitionRow row(String orderNo, String paid, String tax) {
        RecognitionRow r = new RecognitionRow();
        r.orderNo = orderNo;
        r.parentOrderNo = "PO1";
        r.currency = "USD";
        r.paidBooked = paid == null ? null : new BigDecimal(paid);
        r.taxBooked = tax == null ? null : new BigDecimal(tax);
        return r;
    }

    static DisputeClosed closed(String outcome, String amount) {
        return new DisputeClosed(
                "e-c", "DP1", Instant.EPOCH, "DP1", "PAY1", "PO1", "TX1", outcome, Money.usd(amount), "self.vsmall.2c");
    }

    static String sum(Journal j, String account, String dir) {
        return j.postings().stream()
                .filter(p -> p.accountCode().equals(account) && p.direction().equals(dir))
                .map(Posting::amount)
                .reduce(Money.zero(), Money::plus)
                .toPlainString();
    }

    @Test
    void cashSideOpenFeeAndReversal() {
        Journal open = PostingRules.forPayFlow(flow("DISPUTE", -1, "109.59", "DISPUTE"));
        assertThat(open.bizType()).isEqualTo("DISPUTE");
        assertThat(open.bizNo()).isEqualTo("DP1");
        assertThat(sum(open, "DISPUTE_HOLD", "D")).isEqualTo("109.59");
        assertThat(sum(open, "PLATFORM_CLEARING:STRIPE", "C")).isEqualTo("109.59");

        Journal fee = PostingRules.forPayFlow(flow("FEE", -1, "15.00", "DISPUTE"));
        assertThat(sum(fee, "DISPUTE_FEE", "D")).isEqualTo("15.00");
        assertThat(sum(fee, "PLATFORM_CLEARING:STRIPE", "C")).isEqualTo("15.00");

        Journal feeBack = PostingRules.forPayFlow(flow("FEE", 1, "15.00", "DISPUTE"));
        assertThat(sum(feeBack, "PLATFORM_CLEARING:STRIPE", "D")).isEqualTo("15.00");
        assertThat(sum(feeBack, "DISPUTE_FEE", "C")).isEqualTo("15.00");

        Journal won = PostingRules.forPayFlow(flow("DISPUTE_REVERSAL", 1, "109.59", "DISPUTE"));
        assertThat(sum(won, "PLATFORM_CLEARING:STRIPE", "D")).isEqualTo("109.59");
        assertThat(sum(won, "DISPUTE_HOLD", "C")).isEqualTo("109.59");

        // 普通渠道手续费不受影响
        Journal channelFee = PostingRules.forPayFlow(flow("FEE", -1, "3.48", "PAY"));
        assertThat(sum(channelFee, "CHANNEL_FEE", "D")).isEqualTo("3.48");
    }

    @Test
    void lostDisputeReversesTaxPerSubOrder() {
        when(disputeLoss.lostTax("DP1", "PO1", Money.usd("109.59"))).thenReturn(Money.usd("7.60"));
        listener.on(closed("LOST", "109.59"));
        ArgumentCaptor<Journal> j = ArgumentCaptor.forClass(Journal.class);
        verify(ledger).post(j.capture());
        assertThat(j.getValue().bizType()).isEqualTo("DISPUTE");
        assertThat(sum(j.getValue(), "DISPUTE_LOSS", "D")).isEqualTo("101.99");
        assertThat(sum(j.getValue(), "SALES_TAX_PAYABLE", "D")).isEqualTo("7.60");
        assertThat(sum(j.getValue(), "DISPUTE_HOLD", "C")).isEqualTo("109.59");
    }

    @Test
    void acceptedTakesTheTaxSplitFromTheTradeDisputeLedger() {
        // 交易按子单剩余额拆好写在台账上（含已部分退款的子单）；结算不再按入账实付自行拆分
        when(disputeLoss.lostTax("DP1", "PO1", Money.usd("50.00"))).thenReturn(Money.usd("2.91"));
        listener.on(closed("ACCEPTED", "50.00"));
        ArgumentCaptor<Journal> j = ArgumentCaptor.forClass(Journal.class);
        verify(ledger).post(j.capture());
        assertThat(sum(j.getValue(), "SALES_TAX_PAYABLE", "D")).isEqualTo("2.91");
        assertThat(sum(j.getValue(), "DISPUTE_LOSS", "D")).isEqualTo("47.09");
    }

    @Test
    void disputeWithoutParentBooksWholeLoss() {
        assertThat(listener.taxShare("DP1", null, Money.usd("10.00"))).isEqualTo(Money.usd("0.00"));
    }

    @Test
    void wonDoesNotPost() {
        listener.on(closed("WON", "109.59"));
        verify(ledger, never()).post(any());
    }

    static com.yuanyuan.events.trade.OrderClosed orderClosed(String reason, boolean paid) {
        return new com.yuanyuan.events.trade.OrderClosed(
                "e-oc", "S1", Instant.EPOCH, "PO1", 7L, 1L, reason, paid, List.of(), "self.vsmall.2c");
    }

    @Test
    void disputeLostCloseReversesRemainingDeferredRevenue() {
        RecognitionRow r = row("S1", "109.59", "7.60");
        r.deferredBooked = new BigDecimal("101.99");
        r.refundedBefore = new BigDecimal("1.99");
        r.disputeReversed = BigDecimal.ZERO;
        r.version = 3;
        when(mapper.lock("S1")).thenReturn(r);
        when(ledger.post(any())).thenReturn(true);
        when(mapper.update(any(), any())).thenReturn(1);
        listener.on(orderClosed("DISPUTE_LOST", true));
        ArgumentCaptor<Journal> j = ArgumentCaptor.forClass(Journal.class);
        verify(ledger).post(j.capture());
        assertThat(j.getValue().bizType()).isEqualTo("DISPUTE");
        assertThat(j.getValue().bizNo()).isEqualTo("S1");
        assertThat(sum(j.getValue(), "DEFERRED_REVENUE", "D")).isEqualTo("100.00");
        assertThat(sum(j.getValue(), "DISPUTE_LOSS", "C")).isEqualTo("100.00");
        assertThat(r.disputeReversed).isEqualByComparingTo("100.00");
    }

    @Test
    void disputeLostCloseIdempotentAndIgnoresOtherReasons() {
        RecognitionRow r = row("S1", "10.00", "0.00");
        r.deferredBooked = new BigDecimal("10.00");
        r.disputeReversed = new BigDecimal("10.00");
        when(mapper.lock("S1")).thenReturn(r);
        listener.on(orderClosed("DISPUTE_LOST", true)); // 余额 0：不出凭证
        listener.on(orderClosed("ALL_REFUNDED", true));
        listener.on(orderClosed("DISPUTE_LOST", false));
        verify(ledger, never()).post(any());
        verify(mapper, never()).update(any(), any());

        RecognitionRow recognized = row("S1", "10.00", "0.00");
        recognized.deferredBooked = new BigDecimal("10.00");
        recognized.recognizedAt = java.time.LocalDateTime.of(2026, 12, 1, 0, 0);
        when(mapper.lock("S1")).thenReturn(recognized);
        listener.on(orderClosed("DISPUTE_LOST", true));
        verify(ledger, never()).post(any());

        RecognitionRow fresh = row("S1", "10.00", "0.00");
        fresh.deferredBooked = new BigDecimal("10.00");
        when(mapper.lock("S1")).thenReturn(fresh);
        when(ledger.post(any())).thenReturn(false); // 重复事件
        listener.on(orderClosed("DISPUTE_LOST", true));
        verify(mapper, never()).update(any(), any());

        when(mapper.lock("S1")).thenReturn(null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.on(orderClosed("DISPUTE_LOST", true)))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
    }
}
