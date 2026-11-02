package com.yuanyuan.web.admin.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import org.junit.jupiter.api.Test;

class ShippingCenterAdminControllerTest {

    @Test
    void warehouseIdRejectsNonNumericInputAs400() {
        // review 修复：deliveries / handovers 的 warehouseId 曾直接 Long.parseLong，非数字抛 NumberFormatException → 500
        assertThat(ShippingCenterAdminController.optionalWarehouseId(null)).isNull();
        assertThat(ShippingCenterAdminController.optionalWarehouseId(" ")).isNull();
        assertThat(ShippingCenterAdminController.optionalWarehouseId(" 42 ")).isEqualTo(42L);
        assertThat(ShippingCenterAdminController.warehouseId("7")).isEqualTo(7L);
        for (String bad : new String[] {"abc", "-1", "0", "1e3"}) {
            assertThatThrownBy(() -> ShippingCenterAdminController.optionalWarehouseId(bad))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
        }
    }
}
