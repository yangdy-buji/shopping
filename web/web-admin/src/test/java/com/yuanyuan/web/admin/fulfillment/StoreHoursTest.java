package com.yuanyuan.web.admin.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.merchant.api.OpeningHours;
import com.yuanyuan.web.admin.fulfillment.StoreAdminController.StoreHourRange;
import com.yuanyuan.web.admin.fulfillment.StoreAdminController.StoreHours;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 门店营业时间的接口形状（门店自提，cn-#144）。 */
class StoreHoursTest {

    @Test
    void roundTrips() {
        StoreHours h =
                new StoreHours(Map.of("MONDAY", List.of(new StoreHourRange("09:00", "18:00"))), List.of("2027-02-06"));
        assertThat(StoreHours.of(StoreHours.parse(h))).isEqualTo(h);
        assertThat(StoreHours.parse(null)).isEqualTo(OpeningHours.none());
    }

    @Test
    void badHoursAreRejectedWithOneMessage() {
        for (StoreHours bad : List.of(
                new StoreHours(Map.of("FUNDAY", List.of()), null),
                new StoreHours(Map.of("MONDAY", List.of(new StoreHourRange("9点", "18:00"))), null),
                new StoreHours(Map.of("MONDAY", List.of(new StoreHourRange(null, "18:00"))), null),
                new StoreHours(Map.of("MONDAY", List.of(new StoreHourRange("18:00", "09:00"))), null),
                new StoreHours(null, List.of("2027-02-30")))) {
            assertThatThrownBy(() -> StoreHours.parse(bad))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).messageKey())
                    .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeHours");
        }
    }
}
