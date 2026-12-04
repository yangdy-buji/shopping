package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 仓库发货地址保存（中国站后台 C4-2d2，变更 cn-#47）：中国地址要区县、区划代码与手机号，美国地址要两位州代码与邮编；只能改本商家的仓。 */
class ShipFromSaveTest {

    private final StoreFixture f = new StoreFixture();
    private final SellerFulfillmentService service = new SellerFulfillmentService(
            null, null, null, f.ids, f.clock, f.store, null, null, null, null, null, null, null, null, null, null,
            null);

    @BeforeEach
    void ownWarehouse() {
        WarehouseView w = new WarehouseView(
                7L, "HZ", "杭州仓", "OWN", "SELF", null, null, null, 1, Set.of(), List.of(), 0, true, "ACTIVE", 1);
        when(f.warehouses.listWarehouses(1L)).thenReturn(List.of(w));
    }

    @Test
    void chinaAddressIsInsertedWithRegionAndEmptyZip() {
        service.saveShipFrom(1L, china("330106", "13800138000"), 9L);

        ArgumentCaptor<ShipFromAddressRow> row = ArgumentCaptor.forClass(ShipFromAddressRow.class);
        verify(f.shipFrom).insert(row.capture());
        assertThat(row.getValue().warehouseId).isEqualTo(7L);
        assertThat(row.getValue().country).isEqualTo("CN");
        assertThat(row.getValue().state).isEqualTo("浙江省");
        assertThat(row.getValue().district).isEqualTo("西湖区");
        assertThat(row.getValue().regionCode).isEqualTo("330106");
        assertThat(row.getValue().zip).isEmpty();
        assertThat(row.getValue().id).isPositive();
    }

    @Test
    void existingAddressIsUpdated() {
        ShipFromAddressRow existing = new ShipFromAddressRow();
        existing.id = 55L;
        existing.warehouseId = 7L;
        when(f.shipFrom.selectOne(any())).thenReturn(existing);

        service.saveShipFrom(1L, us("CA", "94107"), 9L);

        verify(f.shipFrom).updateById(existing);
        verify(f.shipFrom, never()).insert(any(ShipFromAddressRow.class));
        assertThat(existing.state).isEqualTo("CA");
        assertThat(existing.district).isNull();
        assertThat(existing.regionCode).isNull();
    }

    @Test
    void invalidAddressesAreRejectedWithTheirVariant() {
        expect(china("3301", "13800138000"), "chinaRegion");
        expect(china("330106", "0571-8888"), "chinaPhone");
        expect(us("California", "94107"), "usState");
        expect(us("CA", " "), "usState");
        expect(new ShipFromDto(7L, " ", null, "x", null, "c", null, "CA", "94107", "US", null, "1"), "required");
        expect(
                new ShipFromDto(
                        8L, "张三", null, "文三路 1 号", null, "杭州市", "西湖区", "浙江省", null, "CN", "330106", "13800138000"),
                "warehouse");
        verify(f.shipFrom, never()).insert(any(ShipFromAddressRow.class));
    }

    private void expect(ShipFromDto dto, String variant) {
        assertThatThrownBy(() -> service.saveShipFrom(1L, dto, 9L)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(FulfillmentError.FUL_SHIP_FROM_INVALID.code());
            assertThat(e.messageKey()).isEqualTo("FUL_SHIP_FROM_INVALID." + variant);
        });
    }

    private static ShipFromDto china(String regionCode, String phone) {
        return new ShipFromDto(7L, "张三", null, "文三路 1 号", null, "杭州市", "西湖区", "浙江省", null, "CN", regionCode, phone);
    }

    private static ShipFromDto us(String state, String zip) {
        return new ShipFromDto(
                7L, "Ops", "VoyageSeek", "1 Main St", null, "SF", null, state, zip, "US", null, "4155550100");
    }
}
