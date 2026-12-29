package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerTransferResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentApi.SellerShare;
import com.yuanyuan.payment.api.SellerPayoutApi.OrderShare;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PaySplitMapper;
import com.yuanyuan.payment.infrastructure.PaySplitMapper.PaySplitRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutMapper;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 合单子单的拒绝、等待与退回计算；成功路径在 CnSiteIntegrationTest 经真实接入包覆盖。 */
class SplitPaymentsTest {

    private static final String P = "wechatpay-ecommerce";

    final PaySplitMapper rows = mock(PaySplitMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final SellerPayoutMapper accounts = mock(SellerPayoutMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    SplitPayments splits;
    PaySplitRow row;

    private static Money cny(String v) {
        return Money.of(v, Currency.getInstance("CNY"));
    }

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        PaySupport s = new PaySupport(
                () -> 1L,
                Clock.fixed(Instant.parse("2026-12-29T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        splits = new SplitPayments(rows, txns, accounts, channels, s, new BigDecimal("0.30"));
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.channelPaymentId = "TXN1";
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        row = new PaySplitRow();
        row.splitNo = "TXN1_01";
        row.txnNo = "TXN1";
        row.orderNo = "S1";
        row.sellerId = 9L;
        row.provider = P;
        row.channelAccountId = "1900000109";
        row.amount = new BigDecimal("100.00");
        row.subsidy = new BigDecimal("0.00");
        row.refunded = new BigDecimal("0.00");
        row.givenBack = new BigDecimal("0.00");
        row.currency = "CNY";
        row.status = SplitPayments.HELD;
        when(rows.lock("TXN1_01")).thenReturn(row);
        when(rows.held(eq(9L), any())).thenReturn(List.of(row));
        when(rows.refundReserved("TXN1_01")).thenReturn(BigDecimal.ZERO);
        when(channels.splitFrozen(any())).thenReturn(cny("99.40"));
    }

    private SplitPayments.SettleResult settle(String total, String order) {
        return splits.settle(9L, "SB1", cny(total), List.of(new OrderShare(order, cny(total))));
    }

    private static SellerTransferResult result(String outcome, String code) {
        return new SellerTransferResult(outcome, null, code);
    }

    @Test
    void buyerCannotPayUntilEverySellerCanBePaid() {
        List<SellerShare> shares = List.of(new SellerShare("S1", 9L, cny("100"), cny("0")));
        assertThatThrownBy(() -> splits.requireAccounts(P, shares))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("PAY_SELLER_ACCOUNT_NOT_READY"));
        AccountRow a = new AccountRow();
        a.provider = P;
        a.status = "ACTIVE";
        a.channelAccountId = "1900000109";
        when(accounts.account(9L)).thenReturn(a);
        splits.requireAccounts(P, shares);
    }

    @Test
    void refundMustNameOneOrderAndStayWithinIt() {
        PaySplitRow other = new PaySplitRow();
        other.splitNo = "TXN1_02";
        other.orderNo = "S2";
        when(rows.ofTxn("TXN1")).thenReturn(List.of(row, other));
        assertThat(splits.forRefund("TXN0", null, cny("1"))).isNull();
        assertThatThrownBy(() -> splits.forRefund("TXN1", null, cny("1"))).isInstanceOf(BizException.class);
        assertThat(splits.forRefund("TXN1", "S1", cny("100"))).isEqualTo("TXN1_01");
        when(rows.refundReserved("TXN1_01")).thenReturn(new BigDecimal("60"));
        assertThatThrownBy(() -> splits.forRefund("TXN1", "S1", cny("40.01")))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("PAY_REFUND_EXCEEDED"));
    }

    @Test
    void settlementIsRefusedAsAWholeBeforeAnyMoneyMoves() {
        assertThat(splits.settle(9L, "SB1", cny("1"), List.of()).code()).isEqualTo("NO_HELD_ORDER");
        assertThat(settle("90", "S-OTHER").code()).isEqualTo("ORDER_NOT_HELD");
        // 平台最多分走三成：至少要给商家 69.40
        assertThat(settle("60", "S1").code()).isEqualTo("SPLIT_OUT_OF_RANGE");
        when(rows.refundsInProgress("TXN1_01")).thenReturn(1);
        SplitPayments.SettleResult r = settle("90", "S1");
        assertThat(r.refused()).isTrue();
        assertThat(r.code()).isEqualTo("REFUND_IN_PROGRESS");
        verify(channels, never()).settleSplit(any(), anyString(), any());
    }

    @Test
    void unfinishedSettlementResumesWithTheSameAmounts() {
        row.status = SplitPayments.SETTLING;
        row.subsidyPaid = new BigDecimal("5.00");
        row.platformAmount = new BigDecimal("14.40");
        when(rows.ofBill("SB1")).thenReturn(List.of(row));
        when(channels.subsidizeSplit(any(), anyString(), any()))
                .thenReturn(result("INSUFFICIENT_BALANCE", "NOT_ENOUGH"));
        assertThat(settle("90", "S1").code()).isEqualTo("NOT_ENOUGH");
        verify(channels, never()).settleSplit(any(), anyString(), any());

        when(channels.subsidizeSplit(any(), anyString(), any())).thenReturn(result("DONE", null));
        when(channels.settleSplit(any(), anyString(), any()))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE))
                .thenReturn(result("PROCESSING", null))
                .thenReturn(result("DONE", null));
        assertThat(settle("90", "S1").done()).isFalse();
        assertThat(settle("90", "S1").code()).isEqualTo("PROCESSING");
        verify(rows, never()).settled(anyString(), any());
        assertThat(settle("90", "S1").done()).isTrue();
        verify(channels, times(3)).settleSplit(any(), eq("TXN1_01"), eq(cny("14.40")));
        verify(rows).settled(eq("TXN1_01"), any());
        verify(rows, never()).startSettle(anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void refundAfterSettlementGivesBackThePlatformShareFirst() {
        RefundOrderRow r = new RefundOrderRow();
        r.refundNo = "RF1";
        r.splitNo = "TXN1_01";
        r.amount = new BigDecimal("25.00");
        r.currency = "CNY";
        row.status = SplitPayments.SETTLING;
        assertThat(splits.beforeRefund(r).waitFor()).isEqualTo("SPLIT_SETTLING");

        row.status = SplitPayments.SETTLED;
        row.platformAmount = new BigDecimal("10.00");
        when(rows.giveBackPlanned("TXN1_01", "RF1")).thenReturn(BigDecimal.ZERO);
        // 分账前退过 50，这次退剩下 50 的一半
        when(rows.refundReserved("TXN1_01")).thenReturn(new BigDecimal("75.00"));
        when(channels.giveBackSplit(any(), eq("TXN1_01"), eq("RF1"), eq(cny("5.00"))))
                .thenReturn(result("PROCESSING", null))
                .thenReturn(result("DONE", null));
        when(rows.giveBackDone(eq("RF1"), any())).thenReturn(1);
        assertThat(splits.beforeRefund(r).waitFor()).isEqualTo("SPLIT_GIVE_BACK_PROCESSING");
        verify(rows, never()).addGivenBack(anyString(), any(), any());
        assertThat(splits.beforeRefund(r).waitFor()).isNull();
        verify(rows).addGivenBack(eq("TXN1_01"), eq(new BigDecimal("5.00")), any());
        verify(rows, times(1)).planGiveBack(eq("RF1"), any(), any());
    }

    @Test
    void longHeldMoneyIsReported() {
        when(rows.heldBefore(any())).thenReturn(List.of("TXN1_01"));
        splits.alertLongHeld();
        verify(rows).heldBefore(java.time.LocalDateTime.parse("2026-08-01T10:00:00"));
    }
}
