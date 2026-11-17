package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.payment.api.PaymentBizCodeApi;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 支付单与退款单业务身份回填的写入接口（平台 SPI A4，platform-spi #19）：只写给定身份、空白跳过、批量上限、游标与条数夹紧。 */
class PaymentBizCodeServiceTest {

    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PaymentBizCodeService service;

    PaymentBizCodeServiceTest() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new PaymentBizCodeService(
                new PaySupport(() -> 1L, Clock.systemUTC(), e -> {}, mock(ChannelEventMapper.class), tm), orders);
    }

    @Test
    void fillsPayOrderThenItsRefundsAndSkipsBlankCodes() {
        when(orders.fillBizCode("P1", "self.vsmall.2c")).thenReturn(1);
        when(orders.fillRefundBizCodes("P1")).thenReturn(2);
        Map<String, String> in = new LinkedHashMap<>();
        in.put("P1", "self.vsmall.2c");
        in.put("P2", "");
        in.put("P3", null);

        assertThat(service.backfillBizCodes(in)).isEqualTo(3);
        verify(orders, never()).fillBizCode(org.mockito.ArgumentMatchers.eq("P2"), anyString());
        verify(orders, never()).fillRefundBizCodes("P3");
    }

    @Test
    void rejectsOversizedBatchesAndIgnoresEmptyInput() {
        Map<String, String> big = new HashMap<>();
        for (int i = 0; i <= PaymentBizCodeApi.MAX_BATCH; i++) {
            big.put("P" + i, "2c");
        }
        assertThatThrownBy(() -> service.backfillBizCodes(big)).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.backfillBizCodes(Map.of())).isZero();
        assertThat(service.backfillBizCodes(null)).isZero();
    }

    @Test
    void listingClampsTheLimitAndDefaultsTheCursor() {
        when(orders.parentOrderNosMissingBizCode("", 500)).thenReturn(List.of("P1"));
        when(orders.parentOrderNosMissingBizCode("P1", 1)).thenReturn(List.of());

        assertThat(service.parentOrderNosMissingBizCode(null, 10_000)).containsExactly("P1");
        assertThat(service.parentOrderNosMissingBizCode("P1", 0)).isEmpty();
    }
}
