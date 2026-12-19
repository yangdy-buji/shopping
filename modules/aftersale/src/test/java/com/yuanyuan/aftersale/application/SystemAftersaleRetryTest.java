package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 付款后取消时发货单还没生成（履约 FUL_DELIVERY_NOT_READY）：系统建单不能当作失败吞掉，要抛出让事件消费回滚、由事件补投重来
 * （2026-12-18 中国站蓝绿验证发现：原先售后按拦截失败关闭，不退款又照常发货）；其他业务失败照旧只记日志、不重试。
 */
class SystemAftersaleRetryTest {

    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final AftersaleSupport support = mock(AftersaleSupport.class);
    final AftersaleEventListener listener =
            new AftersaleEventListener(guard, support, null, null, null, null, null, null, null);

    static OrderCancelRequested cancel() {
        return new OrderCancelRequested(
                "evt-1",
                "S1",
                Instant.EPOCH,
                "S1",
                "P1",
                7L,
                1L,
                List.of(11L),
                "BUYER_CANCEL_IN_COOLING",
                "R1",
                "self.vsmall.2c");
    }

    @Test
    void deliveryNotReadyIsRethrownSoTheEventIsResubmitted() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(support.txNew(any())).thenThrow(new BizException(FulfillmentError.FUL_DELIVERY_NOT_READY));
        assertThatThrownBy(() -> listener.on(cancel()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("FUL_DELIVERY_NOT_READY"));
    }

    @Test
    void otherBusinessFailuresAreLoggedNotRetried() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(support.txNew(any())).thenThrow(new BizException(CommonError.COMMON_INVALID_ARGUMENT));
        assertThatCode(() -> listener.on(cancel())).doesNotThrowAnyException();
    }
}
