package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 服务工单规则（迭代 6 切片 6A）：预约与改约判定、爽约去向、完工凭证、区域匹配。 */
class WorkOrderRulesTest {

    static final Instant NOW = Instant.parse("2026-11-04T12:00:00Z");

    static WorkOrderRules.Facts facts(
            WorkOrderStatus st, ServiceType type, boolean combined, boolean hold, boolean delivered, Instant window) {
        return new WorkOrderRules.Facts(st, type, combined, hold, delivered, window);
    }

    @Test
    void installIsBookableOnlyAfterGoodsAreDelivered() {
        assertThat(WorkOrderRules.bookable(
                        facts(WorkOrderStatus.PENDING_SCHEDULE, ServiceType.INSTALL, false, false, false, null)))
                .isFalse();
        assertThat(WorkOrderRules.bookable(
                        facts(WorkOrderStatus.PENDING_SCHEDULE, ServiceType.INSTALL, false, false, true, null)))
                .isTrue();
    }

    @Test
    void deliveryInstallThatLostItsSlotCanBeRebookedBeforeDelivery() {
        assertThat(WorkOrderRules.bookable(facts(
                        WorkOrderStatus.PENDING_SCHEDULE, ServiceType.DELIVERY_INSTALL, false, false, false, null)))
                .isTrue();
    }

    @Test
    void heldOrCombinedWorkOrdersCannotBeBooked() {
        assertThat(WorkOrderRules.bookable(
                        facts(WorkOrderStatus.PENDING_SCHEDULE, ServiceType.INSTALL, false, true, true, null)))
                .isFalse();
        assertThat(WorkOrderRules.bookable(
                        facts(WorkOrderStatus.PENDING_SCHEDULE, ServiceType.HAUL_AWAY, true, false, true, null)))
                .isFalse();
    }

    @Test
    void rescheduleNeedsMoreThanTwentyFourHours() {
        Instant in25h = NOW.plus(Duration.ofHours(25));
        Instant exactly24h = NOW.plus(Duration.ofHours(24));
        assertThat(WorkOrderRules.reschedulable(
                        facts(WorkOrderStatus.DISPATCHED, ServiceType.INSTALL, false, false, true, in25h), NOW))
                .isTrue();
        assertThat(WorkOrderRules.reschedulable(
                        facts(WorkOrderStatus.SCHEDULED, ServiceType.INSTALL, false, false, true, exactly24h), NOW))
                .isFalse();
        assertThat(WorkOrderRules.reschedulable(
                        facts(WorkOrderStatus.IN_PROGRESS, ServiceType.INSTALL, false, false, true, in25h), NOW))
                .isFalse();
    }

    @Test
    void secondNoShowFails() {
        assertThat(WorkOrderRules.afterNoShow(1)).isEqualTo(WorkOrderStatus.PENDING_SCHEDULE);
        assertThat(WorkOrderRules.afterNoShow(2)).isEqualTo(WorkOrderStatus.FAILED);
    }

    @Test
    void completionNeedsPhotoAndSignOff() {
        assertThat(WorkOrderRules.proofComplete(List.of("AFTER_PHOTO"))).isFalse();
        assertThat(WorkOrderRules.proofComplete(List.of("SIGNATURE"))).isFalse();
        assertThat(WorkOrderRules.proofComplete(List.of("AFTER_PHOTO", "SIGNATURE")))
                .isTrue();
        assertThat(WorkOrderRules.proofComplete(List.of("AFTER_PHOTO", "OTP_CONFIRM")))
                .isTrue();
    }

    @Test
    void exactZipBeatsPrefix() {
        assertThat(WorkOrderRules.areaMatch("94607", "94607")).isEqualTo(2);
        assertThat(WorkOrderRules.areaMatch("946", "94607-1234")).isEqualTo(1);
        assertThat(WorkOrderRules.areaMatch("100", "94607")).isZero();
    }

    @Test
    void statusSets() {
        assertThat(WorkOrderStatus.DISPATCHED.cancellable()).isTrue();
        assertThat(WorkOrderStatus.IN_PROGRESS.cancellable()).isFalse();
        assertThat(WorkOrderStatus.FAILED.terminal()).isTrue();
    }
}
