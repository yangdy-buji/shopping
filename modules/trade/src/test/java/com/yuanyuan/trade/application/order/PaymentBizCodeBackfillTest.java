package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.payment.api.PaymentBizCodeApi;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 支付单业务身份回填（平台 SPI A4，platform-spi #19）：游标翻页、查不到或没有身份的跳过、只把查到的交给支付写入。 */
class PaymentBizCodeBackfillTest {

    final PaymentBizCodeApi payments = mock(PaymentBizCodeApi.class);
    final OrderBizCodeQueryApi bizCodes = mock(OrderBizCodeQueryApi.class);
    final PaymentBizCodeBackfill backfill = new PaymentBizCodeBackfill(payments, bizCodes);

    @Test
    void writesFoundCodesAndSkipsUnknownOrBlank() {
        when(payments.parentOrderNosMissingBizCode("", PaymentBizCodeBackfill.BATCH))
                .thenReturn(List.of("P1", "P2", "P3"));
        when(bizCodes.bizCodesByOrderNos(List.of("P1", "P2", "P3")))
                .thenReturn(Map.of("P1", "self.vsmall.2c", "P3", ""));
        when(payments.backfillBizCodes(any())).thenReturn(2);

        PaymentBizCodeBackfill.Result r = backfill.run();

        assertThat(r).isEqualTo(new PaymentBizCodeBackfill.Result(3, 2, 2));
        verify(payments).backfillBizCodes(Map.of("P1", "self.vsmall.2c"));
    }

    @Test
    void pagesWithTheLastNumberAsCursorUntilAShortPage() {
        int batch = PaymentBizCodeBackfill.BATCH;
        assertThat(batch).isEqualTo(500);
        List<String> full = IntStream.range(0, batch)
                .mapToObj(i -> String.format("P%04d", i))
                .toList();
        when(payments.parentOrderNosMissingBizCode(eq(""), anyInt())).thenReturn(full);
        when(payments.parentOrderNosMissingBizCode(eq(full.getLast()), anyInt()))
                .thenReturn(List.of("P9999"));
        when(bizCodes.bizCodesByOrderNos(any())).thenReturn(Map.of());

        PaymentBizCodeBackfill.Result r = backfill.run();

        assertThat(r.scanned()).isEqualTo(batch + 1);
        assertThat(r.skipped()).isEqualTo(batch + 1);
        ArgumentCaptor<String> after = ArgumentCaptor.forClass(String.class);
        verify(payments, org.mockito.Mockito.times(2)).parentOrderNosMissingBizCode(after.capture(), eq(batch));
        assertThat(new ArrayList<>(after.getAllValues())).containsExactly("", full.getLast());
    }

    @Test
    void nothingMissingIsANoOp() {
        when(payments.parentOrderNosMissingBizCode("", PaymentBizCodeBackfill.BATCH))
                .thenReturn(List.of());

        assertThat(backfill.run()).isEqualTo(new PaymentBizCodeBackfill.Result(0, 0, 0));
        verify(bizCodes, org.mockito.Mockito.never()).bizCodesByOrderNos(any());
    }
}
