package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.BuyerInstantApi.Stage;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.RiderStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 买家看到的配送进度（cn-#170）。 */
class BuyerInstantsTest {

    @ParameterizedTest
    @CsvSource({
        "PENDING_INSTANT_PREP,,,PREPARING",
        "READY_FOR_RIDER,CALLING,,FINDING_RIDER",
        "READY_FOR_RIDER,UNKNOWN,CALL_UNKNOWN,FINDING_RIDER",
        "READY_FOR_RIDER,ACCEPTED,,RIDER_ASSIGNED",
        "READY_FOR_RIDER,ARRIVED,,RIDER_AT_STORE",
        "READY_FOR_RIDER,CANCELLED,RIDER_CANCELLED,FINDING_RIDER",
        "SHIPPED,DELIVERING,,DELIVERING",
        "SHIPPED,RETURNED,RETURNED,DELIVERY_FAILED",
        "SHIPPED,FAILED,FAILED_ON_WAY,DELIVERY_FAILED",
        "DELIVERED,DELIVERED,,DELIVERED",
        "INTERCEPTED,CANCELLED,,CANCELED"
    })
    void stageFollowsDeliveryAndRider(DeliveryStatus status, RiderStatus rider, String attention, Stage expected) {
        assertThat(BuyerInstants.stage(status, rider, attention)).isEqualTo(expected);
    }
}
