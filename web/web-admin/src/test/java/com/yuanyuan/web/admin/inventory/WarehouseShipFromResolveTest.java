package com.yuanyuan.web.admin.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.GeoRegionApi.RegionPath;
import com.yuanyuan.web.admin.inventory.WarehouseShippingAdminController.ShipFromSaveRequest;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 发货地址保存前的区划回填（C4-2d2，变更 cn-#47）：中国地址的省市区名称以 regionCode 为准，不信任前端传的名称。 */
class WarehouseShipFromResolveTest {

    private final GeoRegionApi geo = mock(GeoRegionApi.class);
    private final WarehouseShippingAdminController controller = new WarehouseShippingAdminController(
            mock(SellerFulfillmentApi.class), mock(WarehouseAdminApi.class), geo, mock(AuditApi.class), null);

    @Test
    void chinaNamesComeFromTheRegionCode() {
        when(geo.path("330106")).thenReturn(Optional.of(new RegionPath("330106", "浙江省", "杭州市", "西湖区", true, true)));
        ShipFromDto d = controller.resolved(7L, cn("330106", "随便写的省"));
        assertThat(d.state()).isEqualTo("浙江省");
        assertThat(d.city()).isEqualTo("杭州市");
        assertThat(d.district()).isEqualTo("西湖区");
        assertThat(d.country()).isEqualTo("CN");
        assertThat(d.regionCode()).isEqualTo("330106");
        assertThat(d.warehouseId()).isEqualTo(7L);
    }

    @Test
    void cityWithoutDistrictsFallsBackToCityName() {
        when(geo.path("441900")).thenReturn(Optional.of(new RegionPath("441900", "广东省", "东莞市", null, true, true)));
        ShipFromDto d = controller.resolved(7L, cn("441900", null));
        assertThat(d.district()).isEqualTo("东莞市");
    }

    @Test
    void nonLeafDisabledOrUnknownRegionIsRejected() {
        when(geo.path("330100")).thenReturn(Optional.of(new RegionPath("330100", "浙江省", "杭州市", null, false, true)));
        when(geo.path("330199")).thenReturn(Optional.of(new RegionPath("330199", "浙江省", "杭州市", "旧区", true, false)));
        when(geo.path("999999")).thenReturn(Optional.empty());
        for (String code : new String[] {"330100", "330199", "999999", "33"}) {
            assertThatThrownBy(() -> controller.resolved(7L, cn(code, null)))
                    .as(code)
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.messageKey()).isEqualTo("FUL_SHIP_FROM_INVALID.chinaRegion"));
        }
        assertThatThrownBy(() -> controller.resolved(7L, cn(null, null))).isInstanceOf(BizException.class);
    }

    @Test
    void usAddressPassesThroughWithoutRegion() {
        ShipFromDto d = controller.resolved(
                7L,
                new ShipFromSaveRequest(
                        "Ops", null, "1 Main St", null, "Oakland", "ignored", "CA", "94607", "US", null, "4155550100"));
        assertThat(d.state()).isEqualTo("CA");
        assertThat(d.district()).isNull();
        assertThat(d.regionCode()).isNull();
    }

    private static ShipFromSaveRequest cn(String code, String state) {
        return new ShipFromSaveRequest("张三", null, "文三路 1 号", null, null, null, state, null, "CN", code, "13800138000");
    }
}
