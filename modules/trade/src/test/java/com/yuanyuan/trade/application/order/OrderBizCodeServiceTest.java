package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** 按订单号批量查业务身份与父单身份（平台 SPI 计划 A3b，变更 platform-spi #14）。 */
class OrderBizCodeServiceTest {

    private final TradeOrderMapper mapper = mock(TradeOrderMapper.class);
    private final OrderBizCodeService service = new OrderBizCodeService(mapper);

    private static TradeOrderRow row(String orderNo, String parentOrderNo, String bizCode) {
        TradeOrderRow r = new TradeOrderRow();
        r.orderNo = orderNo;
        r.parentOrderNo = parentOrderNo;
        r.bizCode = bizCode;
        return r;
    }

    @Test
    void childReturnsOwnIdentityAndMixedParentReturnsCommonAncestor() {
        // 第一次按子单号查，第二次按剩余号（父单号、未知号）查子单
        when(mapper.selectList(any()))
                .thenReturn(List.of(row("S-VOU", "P-MIX", "voucher.self.vsmall.2c")))
                .thenReturn(List.of(
                        row("S-PHY", "P-MIX", "self.vsmall.2c"),
                        row("S-VOU", "P-MIX", "voucher.self.vsmall.2c"),
                        row("S-ONE", "P-ONE", "credential.self.vsmall.2c")));

        Map<String, String> out = service.bizCodesByOrderNos(List.of("S-VOU", "P-MIX", "P-ONE", "UNKNOWN"));

        assertThat(out)
                .containsExactly(
                        Map.entry("S-VOU", "voucher.self.vsmall.2c"),
                        Map.entry("P-MIX", "self.vsmall.2c"),
                        Map.entry("P-ONE", "credential.self.vsmall.2c"))
                .doesNotContainKey("UNKNOWN");
        verify(mapper, times(2)).selectList(any());
    }

    @Test
    void unknownOrderNosAreNotReturned() {
        when(mapper.selectList(any())).thenReturn(List.of());
        assertThat(service.bizCodesByOrderNos(List.of("NOPE-1", "NOPE-2"))).isEmpty();
    }

    @Test
    void childWinsOverParentWithSameNumberAndNoCommonAncestorIsEmptyString() {
        Map<String, String> out = OrderBizCodeService.assemble(
                List.of("X", "P-2B"),
                List.of(row("X", "P-X", "self.vsmall.2c")),
                List.of(
                        row("X-1", "X", "voucher.self.vsmall.2c"),
                        row("B-1", "P-2B", "self.vsmall.2c"),
                        row("B-2", "P-2B", "2b")));
        assertThat(out).containsEntry("X", "self.vsmall.2c").containsEntry("P-2B", "");
    }

    @Test
    void allChildrenResolvedSkipsParentQuery() {
        when(mapper.selectList(any())).thenReturn(List.of(row("S-1", "P-1", "self.vsmall.2c")));
        assertThat(service.bizCodesByOrderNos(List.of("S-1", "S-1"))).containsOnly(Map.entry("S-1", "self.vsmall.2c"));
        verify(mapper, times(1)).selectList(any());
    }

    @Test
    void emptyNullAndBlankInputsDoNotQuery() {
        assertThat(service.bizCodesByOrderNos(null)).isEmpty();
        assertThat(service.bizCodesByOrderNos(List.of())).isEmpty();
        assertThat(service.bizCodesByOrderNos(Arrays.asList(null, " ", ""))).isEmpty();
        verify(mapper, never()).selectList(any());
    }

    @Test
    void atMost500PerCall() {
        when(mapper.selectList(any())).thenReturn(List.of());
        List<String> ok = IntStream.range(0, OrderBizCodeQueryApi.MAX_BATCH)
                .mapToObj(i -> "S-" + i)
                .toList();
        assertThat(service.bizCodesByOrderNos(ok)).isEmpty();

        List<String> tooMany = new ArrayList<>(ok);
        tooMany.add("S-500");
        assertThatThrownBy(() -> service.bizCodesByOrderNos(tooMany)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT);
            assertThat(e.messageKey())
                    .isEqualTo(MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.bizCodeBatchTooLarge")
                            .key());
        });
    }

    @Test
    void parentBizCodeIsCommonAncestorOfChildren() {
        when(mapper.selectList(any()))
                .thenReturn(List.of(
                        row("S-PHY", "P-MIX", "self.vsmall.2c"), row("S-VOU", "P-MIX", "voucher.self.vsmall.2c")))
                .thenReturn(List.of());
        assertThat(service.parentBizCode("P-MIX")).isEqualTo("self.vsmall.2c");
        assertThat(service.parentBizCode("P-NONE")).isEmpty();
        assertThat(service.parentBizCode(null)).isEmpty();
    }
}
