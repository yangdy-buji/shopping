package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** 自提单买家能不能自己取消（cn-#148）：截单前可以，截单后不行，门店到点没备好时放开，备好后逾期不行。 */
class PickupCancelLockTest {

    /** 门店时区 12 月 30 日 13:00 可取，前一天 23:00 截单。 */
    private static final Instant READY = Instant.parse("2026-12-30T05:00:00Z");

    private static final Instant CUTOFF = Instant.parse("2026-12-29T15:00:00Z");

    @Test
    void cutoffIsTheEveningBeforeTheReadyDay() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        var s = new PickupSettings(null, null, 1L, true, true, null, null, LocalTime.of(23, 0), LocalTime.of(13, 0));
        assertThat(s.cancelUntil(READY, zone)).isEqualTo(CUTOFF);
        assertThat(s.cancelUntil(null, zone)).isNull();
        assertThat(new PickupSettings(null, null, 1L, true, true, 30, null).cancelUntil(READY, zone))
                .isNull();
    }

    @Test
    void preparingOrderLocksAtCutoffAndReopensWhenTheStoreIsLate() {
        assertThat(lock(DeliveryStatus.PENDING_PICKUP_PREP, CUTOFF.minusSeconds(1)))
                .isNull();
        assertThat(lock(DeliveryStatus.PENDING_PICKUP_PREP, CUTOFF)).isEqualTo(PickupApi.LOCK_CUTOFF);
        assertThat(lock(DeliveryStatus.PENDING_PICKUP_PREP, READY)).isNull();
    }

    @Test
    void readyOrderIsLockedAndTurnsOverdueAfterTheDeadline() {
        assertThat(lock(DeliveryStatus.READY_FOR_PICKUP, READY.plusSeconds(60))).isEqualTo(PickupApi.LOCK_CUTOFF);
        assertThat(lock(DeliveryStatus.READY_FOR_PICKUP, READY.plusSeconds(86_400)))
                .isEqualTo(PickupApi.LOCK_OVERDUE);
        assertThat(lock(DeliveryStatus.DELIVERED, READY)).isNull();
    }

    @Test
    void withoutCutoffOnlyOverdueLocks() {
        PickupOrderRow po = row(DeliveryStatus.READY_FOR_PICKUP);
        po.cancelUntil = null;
        assertThat(PickupStores.cancelLock(po, delivery(DeliveryStatus.READY_FOR_PICKUP), null, READY.plusSeconds(60)))
                .isNull();
        assertThat(PickupStores.cancelLock(
                        po, delivery(DeliveryStatus.READY_FOR_PICKUP), null, READY.plusSeconds(86_400)))
                .isEqualTo(PickupApi.LOCK_OVERDUE);
    }

    private static String lock(DeliveryStatus status, Instant now) {
        return PickupStores.cancelLock(row(status), delivery(status), null, now);
    }

    private static PickupOrderRow row(DeliveryStatus status) {
        PickupOrderRow po = new PickupOrderRow();
        po.expectedReadyAt = FulfillmentStore.ldt(READY);
        po.cancelUntil = FulfillmentStore.ldt(CUTOFF);
        if (status == DeliveryStatus.READY_FOR_PICKUP) {
            po.holdFrom = FulfillmentStore.ldt(READY);
            po.holdDays = 1;
            po.extendedDays = 0;
        }
        return po;
    }

    private static DeliveryOrderRow delivery(DeliveryStatus status) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.status = status.name();
        return d;
    }
}
