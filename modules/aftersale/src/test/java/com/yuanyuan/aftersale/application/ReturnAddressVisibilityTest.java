package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import org.junit.jupiter.api.Test;

/** 自寄退货地址只在自寄、等待寄回或寄回途中、已定退货仓时给买家（小程序审计 S3，cn-#60）。 */
class ReturnAddressVisibilityTest {

    static OrderRow row(String method, String status, Long warehouseId) {
        OrderRow o = new OrderRow();
        o.returnMethod = method;
        o.status = status;
        o.returnWarehouseId = warehouseId;
        o.sellerId = 1L;
        return o;
    }

    @Test
    void onlyBuyerSelfShipWhileTheReturnIsPending() {
        assertThat(AftersaleViews.showsReturnAddress(row("BUYER_SELF", "WAIT_BUYER_RETURN", 7L)))
                .isTrue();
        assertThat(AftersaleViews.showsReturnAddress(row("BUYER_SELF", "WAIT_SELLER_RECEIVE", 7L)))
                .isTrue();
        assertThat(AftersaleViews.showsReturnAddress(row("BUYER_SELF", "REFUNDED", 7L)))
                .isFalse();
        assertThat(AftersaleViews.showsReturnAddress(row("PREPAID_LABEL", "WAIT_BUYER_RETURN", 7L)))
                .isFalse();
        assertThat(AftersaleViews.showsReturnAddress(row("BUYER_SELF", "WAIT_BUYER_RETURN", null)))
                .isFalse();
        assertThat(AftersaleViews.showsReturnAddress(row(null, "WAIT_BUYER_RETURN", 7L)))
                .isFalse();
    }
}
