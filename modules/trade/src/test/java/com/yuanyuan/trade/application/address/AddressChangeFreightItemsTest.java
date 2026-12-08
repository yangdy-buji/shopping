package com.yuanyuan.trade.application.address;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.infrastructure.OrderItemRow;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 改地址重算运费的计费行与只有赠品的子单判定（变更 iteration-5 #844：与结算一致，赠品不计运费）。 */
class AddressChangeFreightItemsTest {

    static OrderItemRow row(long offerId, String type) {
        OrderItemRow r = new OrderItemRow();
        r.offerId = offerId;
        r.itemType = type;
        return r;
    }

    @Test
    void giftAndServiceLinesAreNotFreightLines() {
        List<OrderItemRow> rows = List.of(row(1, "GOODS"), row(2, "GIFT"), row(3, "SERVICE"));
        assertThat(AddressChangePlanner.freightItems(rows))
                .extracting(r -> r.offerId)
                .containsExactly(1L);
    }

    @Test
    void subOrderWithOnlyGiftsIsGiftOnly() {
        assertThat(AddressChangePlanner.giftOnly(List.of(row(2, "GIFT")))).isTrue();
        assertThat(AddressChangePlanner.giftOnly(List.of(row(2, "GIFT"), row(3, "SERVICE"))))
                .isTrue();
    }

    @Test
    void subOrderWithGoodsOrNoGiftIsNotGiftOnly() {
        assertThat(AddressChangePlanner.giftOnly(List.of(row(1, "GOODS"), row(2, "GIFT"))))
                .isFalse();
        assertThat(AddressChangePlanner.giftOnly(List.of(row(3, "SERVICE")))).isFalse();
        assertThat(AddressChangePlanner.giftOnly(List.of())).isFalse();
    }
}
