package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.OfflineRefundCommand;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 线下退款登记与双人复核（切片 P A17，变更 iteration-4 #361、#362）；端到端见 app PaymentFlowIntegrationTest。 */
class PaymentOpsAdminServiceTest {

    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final RefundMapper refunds = mock(RefundMapper.class);
    final ChannelEventMapper flows = mock(ChannelEventMapper.class);
    final PaymentApi payments = mock(PaymentApi.class);
    final RefundExceptions exceptions = mock(RefundExceptions.class);
    final List<Object> events = new CopyOnWriteArrayList<>();
    PaymentOpsAdminService service;
    RefundOrderRow refund;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                events::add,
                flows,
                tm);
        service = new PaymentOpsAdminService(s, orders, txns, refunds, flows, payments, exceptions);
        refund = new RefundOrderRow();
        refund.refundNo = "RF1";
        refund.payNo = "PAY1";
        refund.txnNo = "TXN1";
        refund.bizType = "AFTERSALE";
        refund.bizNo = "AS1";
        refund.amount = new BigDecimal("12.50");
        refund.currency = "USD";
        refund.status = "FAILED";
        refund.provider = "stripe";
        refund.refundMethod = "ONLINE";
        when(refunds.lockByRefundNo("RF1")).thenReturn(refund);
        when(refunds.findByRefundNo("RF1")).thenReturn(refund);
        PayOrderRow o = new PayOrderRow();
        o.payNo = "PAY1";
        o.parentOrderNo = "PO1";
        when(orders.findByPayNo("PAY1")).thenReturn(o);
        when(flows.insertFlowIgnore(any())).thenReturn(1);
    }

    @Test
    void requestValidatesChannelAndReference() {
        assertThatThrownBy(() -> service.requestOfflineRefund(new OfflineRefundCommand("RF1", "CASH", "1", null, 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_OFFLINE_REFUND_INVALID");
        assertThatThrownBy(() -> service.requestOfflineRefund(new OfflineRefundCommand("RF1", "CHECK", " ", null, 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_OFFLINE_REFUND_INVALID");
    }

    @Test
    void requestMovesFailedToPendingAndReservesAgain() {
        when(refunds.startOffline(eq("RF1"), eq("CHECK"), eq("10023"), any(), eq(3L), any()))
                .thenReturn(1);
        when(txns.reserveRefund(eq("TXN1"), eq(new BigDecimal("12.50")), any())).thenReturn(1);
        service.requestOfflineRefund(new OfflineRefundCommand("RF1", "check", "10023", "card closed", 3L));
        verify(txns).reserveRefund(eq("TXN1"), eq(new BigDecimal("12.50")), any());
    }

    @Test
    void requestRejectsNonFailedAndInsufficientBalance() {
        when(refunds.startOffline(anyString(), anyString(), anyString(), any(), anyLong(), any()))
                .thenReturn(0);
        assertThatThrownBy(() -> service.requestOfflineRefund(new OfflineRefundCommand("RF1", "CHECK", "1", null, 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_STATE");
        when(refunds.startOffline(anyString(), anyString(), anyString(), any(), anyLong(), any()))
                .thenReturn(1);
        PayTransactionRow t = new PayTransactionRow();
        t.refundHold = true;
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        assertThatThrownBy(() -> service.requestOfflineRefund(new OfflineRefundCommand("RF1", "CHECK", "1", null, 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_ON_HOLD");
    }

    @Test
    void reviewerMustDifferFromRequester() {
        refund.status = "OFFLINE_PENDING";
        refund.offlineRequestedBy = 3L;
        assertThatThrownBy(() -> service.reviewOfflineRefund("RF1", true, 3L))
                .hasFieldOrPropertyWithValue("code", "PAY_REVIEW_REQUIRED");
        verify(refunds, never()).approveOffline(anyString(), anyLong(), any());
    }

    /** 全局 review 2026-12-19 C-09：预留不在时线下退款复核抛错回滚，不记已退、不发成功事件。 */
    @Test
    void approvingAnOfflineRefundWhoseReservationIsGoneFails() {
        refund.status = "OFFLINE_PENDING";
        refund.offlineRequestedBy = 3L;
        when(refunds.approveOffline(eq("RF1"), eq(4L), any())).thenReturn(1);
        when(txns.confirmRefund(eq("TXN1"), any(), any())).thenReturn(0);
        assertThatThrownBy(() -> service.reviewOfflineRefund("RF1", true, 4L))
                .isInstanceOf(IllegalStateException.class);
        verify(orders, never()).addRefunded(anyString(), anyString(), any(), any());
        assertThat(events.stream().filter(RefundSucceeded.class::isInstance)).isEmpty();
    }

    @Test
    void approvedOfflineRefundRecordsBankFlowAndRefundSucceeded() {
        refund.status = "OFFLINE_PENDING";
        refund.offlineRequestedBy = 3L;
        when(refunds.approveOffline(eq("RF1"), eq(4L), any())).thenReturn(1);
        when(txns.confirmRefund(eq("TXN1"), eq(new BigDecimal("12.50")), any())).thenReturn(1);
        service.reviewOfflineRefund("RF1", true, 4L);
        verify(txns).confirmRefund(eq("TXN1"), eq(new BigDecimal("12.50")), any());
        verify(orders).addRefunded(eq("PAY1"), eq("TXN1"), eq(new BigDecimal("12.50")), any());
        verify(exceptions).autoResolve("RF1");
        PayFlowRecorded flow = events.stream()
                .filter(PayFlowRecorded.class::isInstance)
                .map(PayFlowRecorded.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(flow.provider()).isEqualTo("offline");
        assertThat(flow.type()).isEqualTo("REFUND");
        assertThat(flow.channelRef()).isEqualTo("RF1");
        RefundSucceeded ok = events.stream()
                .filter(RefundSucceeded.class::isInstance)
                .map(RefundSucceeded.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(ok.method()).isEqualTo("OFFLINE");
        assertThat(ok.bizNo()).isEqualTo("AS1");
    }

    @Test
    void rejectedOfflineRefundReleasesReservation() {
        refund.status = "OFFLINE_PENDING";
        refund.offlineRequestedBy = 3L;
        when(refunds.rejectOffline(eq("RF1"), eq(4L), any())).thenReturn(1);
        service.reviewOfflineRefund("RF1", false, 4L);
        verify(txns).releaseRefund(eq("TXN1"), eq(new BigDecimal("12.50")), any());
        assertThat(events).isEmpty();
    }

    @Test
    void retryOnlyForFailed() {
        refund.status = "SUCCEEDED";
        assertThatThrownBy(() -> service.retryRefund("RF1", 3L))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_STATE");
        refund.status = "FAILED";
        service.retryRefund("RF1", 3L);
        verify(payments).retryRefund("RF1", 3L);
        assertThat(PaymentOpsAdminService.actions("OFFLINE_PENDING")).containsExactly("OFFLINE_REVIEW");
    }
}
