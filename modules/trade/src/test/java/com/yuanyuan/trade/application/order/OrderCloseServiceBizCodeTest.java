package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 关单前 tryClose 带父单业务身份（平台 SPI A4，platform-spi #18）：从未发起支付时支付侧落的墓碑行用它。 */
class OrderCloseServiceBizCodeTest {

    @Test
    void tryClosePassesTheParentBizCode() {
        OrderLines orders = mock(OrderLines.class);
        PaymentApi payment = mock(PaymentApi.class);
        OrderBizCodeService bizCodes = mock(OrderBizCodeService.class);
        Instant now = Instant.parse("2026-11-17T00:00:00Z");
        ParentOrderRow p = new ParentOrderRow();
        p.parentOrderNo = "P1";
        p.payStatus = "UNPAID";
        p.payDeadline = LocalDateTime.ofInstant(now.plusSeconds(600), ZoneOffset.UTC);
        when(orders.parent("P1")).thenReturn(p);
        when(bizCodes.parentBizCode("P1")).thenReturn("self.vsmall.2c");
        when(payment.tryClose("P1", "BUYER_CANCEL", "self.vsmall.2c")).thenReturn(CloseOutcome.PAYING);
        OrderCloseService service = new OrderCloseService(
                orders, null, payment, null, null, null, null, null, null, Clock.fixed(now, ZoneOffset.UTC), bizCodes);

        // PAYING 时买家取消直接报“支付处理中”，之后的关单步骤不执行：本用例只看 tryClose 的入参
        assertThatThrownBy(() -> service.close("P1", CloseReason.BUYER_CANCEL, OperatorType.BUYER, 7L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(TradeError.TRADE_PAYMENT_IN_PROGRESS.code());
        verify(payment).tryClose("P1", "BUYER_CANCEL", "self.vsmall.2c");
    }
}
