package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.infrastructure.AftersaleLineMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleMiscMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.trade.api.TradeInternalApi;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 售后列表摘要按页批量取行、退货运单与商品图（全局 review，变更 iteration-5 #854）。 */
class AftersaleSummaryBatchTest {

    static OrderRow order(String no) {
        OrderRow o = new OrderRow();
        o.aftersaleNo = no;
        o.orderNo = "O" + no;
        o.type = "RETURN_REFUND";
        o.status = "WAIT_BUYER_RETURN";
        o.initiator = "BUYER";
        o.returnMethod = "BUYER_SELF";
        o.createdAt = LocalDateTime.of(2026, 12, 1, 0, 0);
        return o;
    }

    static ItemRow item(String no, long itemId, String type, String title) {
        ItemRow i = new ItemRow();
        i.aftersaleNo = no;
        i.itemId = itemId;
        i.itemType = type;
        i.title = title;
        return i;
    }

    @Test
    void aPageOfSummariesQueriesOncePerKindAndKeepsEachRowsOwnFacts() {
        AftersaleLineMapper lines = mock(AftersaleLineMapper.class);
        AftersaleMiscMapper misc = mock(AftersaleMiscMapper.class);
        TradeInternalApi trade = mock(TradeInternalApi.class);
        when(lines.itemsOf(anyCollection()))
                .thenReturn(List.of(
                        item("A1", 11, "GIFT", "gift"),
                        item("A1", 12, "GOODS", "shoe"),
                        item("A2", 21, "GOODS", "hat")));
        ReturnShipmentRow shipment = new ReturnShipmentRow();
        shipment.aftersaleNo = "A2";
        when(misc.shipmentsOf(anyCollection())).thenReturn(List.of(shipment));
        when(trade.itemImages(any())).thenReturn(Map.of(12L, "img-12", 21L, "img-21"));
        AftersaleViews views = new AftersaleViews(
                new AftersaleStore(null, lines, misc, null),
                ReturnAddressVisibilityTest.provider(null),
                ReturnAddressVisibilityTest.provider(trade),
                ReturnAddressVisibilityTest.provider(null),
                ReturnAddressVisibilityTest.provider(null));

        List<AftersaleSummaryView> out = views.summaries(List.of(order("A1"), order("A2"), order("A3")), false);

        assertThat(out).extracting(AftersaleSummaryView::aftersaleNo).containsExactly("A1", "A2", "A3");
        assertThat(out).extracting(AftersaleSummaryView::firstItemTitle).containsExactly("shoe", "hat", null);
        assertThat(out).extracting(AftersaleSummaryView::firstItemImage).containsExactly("img-12", "img-21", null);
        verify(lines, times(1)).itemsOf(List.of("A1", "A2", "A3"));
        verify(misc, times(1)).shipmentsOf(List.of("A1", "A2", "A3"));
        verify(trade, times(1)).itemImages(any());
        verify(lines, never()).items(anyString());
        verify(misc, never()).shipment(anyString());
    }

    @Test
    void internalSummariesSkipShipmentsAndImages() {
        AftersaleLineMapper lines = mock(AftersaleLineMapper.class);
        AftersaleMiscMapper misc = mock(AftersaleMiscMapper.class);
        TradeInternalApi trade = mock(TradeInternalApi.class);
        when(lines.itemsOf(anyCollection())).thenReturn(List.of(item("A1", 12, "GOODS", "shoe")));
        AftersaleViews views = new AftersaleViews(
                new AftersaleStore(null, lines, misc, null),
                ReturnAddressVisibilityTest.provider(null),
                ReturnAddressVisibilityTest.provider(trade),
                ReturnAddressVisibilityTest.provider(null),
                ReturnAddressVisibilityTest.provider(null));

        List<AftersaleSummaryView> out = views.summaries(List.of(order("A1")), true);

        assertThat(out.getFirst().firstItemTitle()).isEqualTo("shoe");
        assertThat(out.getFirst().actions()).isEmpty();
        verify(misc, never()).shipmentsOf(anyCollection());
        verify(trade, never()).itemImages(any());
        assertThat(views.summaries(List.of(), false)).isEmpty();
    }
}
