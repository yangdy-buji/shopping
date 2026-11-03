package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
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

/** 渠道实收校验：与尝试金额不一致不推进状态、不发事件（成功主路径在 PaymentFlowIntegrationTest 中经 stripe-mock 覆盖）。 */
class PaymentResultProcessorTest {

    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final List<Object> published = new ArrayList<>();
    PaymentResultProcessor processor;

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
        processor = new PaymentResultProcessor(
                s, orders, txns, mock(RefundEngine.class), mock(PayRedis.class), mock(PostPaymentService.class));

        PayTransactionRow t = new PayTransactionRow();
        t.id = 1L;
        t.version = 0;
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        t.provider = "stripe";
        t.status = "PROCESSING";
        t.amount = new BigDecimal("10.00");
        t.currency = "USD";
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        when(txns.lockByTxnNo("TXN1")).thenReturn(t);
        PayOrderRow o = new PayOrderRow();
        o.id = 2L;
        o.version = 0;
        o.payNo = "PAY1";
        o.parentOrderNo = "P1";
        o.status = "WAIT_PAY";
        o.amount = new BigDecimal("10.00");
        o.currency = "USD";
        when(orders.lockByPayNo("PAY1")).thenReturn(o);
    }

    @Test
    void receivedAmountDifferentIsAnAmountMismatch() {
        assertThat(processor.succeed("TXN1", Money.usd("9.99"), "ch_1", "txn_1"))
                .isEqualTo(PaymentResultProcessor.Outcome.AMOUNT_MISMATCH);

        verify(txns, never()).markSucceeded(anyLong(), anyInt(), any(), any(), any());
        assertThat(published).isEmpty();
    }
}
