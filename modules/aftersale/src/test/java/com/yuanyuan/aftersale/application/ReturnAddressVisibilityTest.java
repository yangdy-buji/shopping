package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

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

    @SuppressWarnings("unchecked")
    static <T> ObjectProvider<T> provider(T bean) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(bean);
        return p;
    }

    static WarehouseView warehouse(long id) {
        return new WarehouseView(
                id,
                "HZ",
                "杭州仓",
                "SELF_OPERATED",
                "PLATFORM",
                new AddressDto("文一西路 1 号", null, "杭州市", "浙江省", "310000", "CN", "余杭区", "330110"),
                null,
                null,
                1,
                Set.of(),
                List.of(),
                0,
                true,
                "ACTIVE",
                0);
    }

    static AftersaleViews views(SellerFulfillmentApi f, WarehouseAdminApi w) {
        return new AftersaleViews(null, provider(null), provider(null), provider(f), provider(w));
    }

    @Test
    void warehouseOfAnotherSellerGivesNoAddressWithoutCallingShipFrom() {
        // getShipFrom 对非本商家仓库抛业务异常，会把详情的事务标成只能回滚：先确认归属再查
        SellerFulfillmentApi f = mock(SellerFulfillmentApi.class);
        WarehouseAdminApi w = mock(WarehouseAdminApi.class);
        when(w.listWarehouses(1L)).thenReturn(List.of(warehouse(8L)));
        assertThat(views(f, w).returnAddress(1L, 7L)).isNull();
        verify(f, never()).getShipFrom(anyLong(), anyLong());
    }

    @Test
    void shipFromAddressFirstThenWarehouseAddress() {
        SellerFulfillmentApi f = mock(SellerFulfillmentApi.class);
        WarehouseAdminApi w = mock(WarehouseAdminApi.class);
        when(w.listWarehouses(1L)).thenReturn(List.of(warehouse(7L)));
        when(f.getShipFrom(1L, 7L))
                .thenReturn(Optional.of(new ShipFromDto(
                        7L, "", "悦选", "文一西路 2 号", null, "杭州市", "余杭区", "浙江省", "310000", "CN", "330110", "13800000000")));
        var a = views(f, w).returnAddress(1L, 7L);
        assertThat(a.name()).isEqualTo("悦选");
        assertThat(a.phone()).isEqualTo("13800000000");
        assertThat(a.line1()).isEqualTo("文一西路 2 号");

        when(f.getShipFrom(1L, 7L)).thenReturn(Optional.empty());
        var b = views(f, w).returnAddress(1L, 7L);
        assertThat(b.name()).isEqualTo("杭州仓");
        assertThat(b.phone()).isNull();
        assertThat(b.district()).isEqualTo("余杭区");
    }
}
