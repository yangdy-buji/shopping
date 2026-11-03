package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.CheckoutApi.CheckoutResult;
import com.yuanyuan.trade.api.CheckoutApi.DeliveryEstimateView;
import com.yuanyuan.trade.api.CheckoutApi.SplitGroupView;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 换仓直接落单的预计送达比对（iteration-4 #330）：只比各行的送达窗口，不比分组键、仓与截单标志。 */
class WarehouseSwitchDeliveryTest {

    static SplitGroupView withEstimate(String key, DeliveryEstimateView d) {
        SplitGroupView g = CheckoutCalculatorTest.group(key, 1, "5.99", "10.00");
        return new SplitGroupView(
                g.groupKey(),
                g.sellerId(),
                g.shopName(),
                g.fulfillmentType(),
                g.deliveryBy(),
                "Ships from NJ",
                g.needsShipping(),
                g.shippingMethodOptions(),
                g.shippingMethod(),
                g.freight(),
                d,
                g.lines());
    }

    static CheckoutResult result(SplitGroupView g) {
        return CheckoutCalculatorTest.result(List.of(g), "1.00");
    }

    @Test
    void sameWindowUnderAnotherGroupKeyIsUnchanged() {
        LocalDate d = LocalDate.of(2026, 11, 10);
        CheckoutResult before =
                result(withEstimate("1|OAK1|STANDARD", new DeliveryEstimateView(d, d.plusDays(2), true)));
        CheckoutResult after =
                result(withEstimate("1|EWR9|STANDARD", new DeliveryEstimateView(d, d.plusDays(2), false)));
        assertThat(CheckoutApplicationService.sameDelivery(before, after)).isTrue();
    }

    @Test
    void laterWindowOrMissingEstimateIsAChange() {
        LocalDate d = LocalDate.of(2026, 11, 10);
        CheckoutResult before = result(withEstimate("g1", new DeliveryEstimateView(d, d.plusDays(2), true)));
        assertThat(CheckoutApplicationService.sameDelivery(
                        before, result(withEstimate("g2", new DeliveryEstimateView(d, d.plusDays(4), true)))))
                .isFalse();
        assertThat(CheckoutApplicationService.sameDelivery(before, result(withEstimate("g2", null))))
                .isFalse();
        assertThat(CheckoutApplicationService.sameDelivery(
                        result(withEstimate("g1", null)), result(withEstimate("g2", null))))
                .isTrue();
    }
}
