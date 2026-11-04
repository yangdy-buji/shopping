package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.domain.ServiceRefundRules.Linked;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 主商品退款时服务子行的联动（迭代 6 切片 6A；售后“增值服务”第 2 条、专题“增值服务”售后表）。 */
class ServiceRefundRulesTest {

    @Test
    void unstartedServiceIsAlwaysCanceledAndRefunded() {
        for (WorkOrderStatus s : new WorkOrderStatus[] {
            WorkOrderStatus.PENDING_SCHEDULE, WorkOrderStatus.SCHEDULED, WorkOrderStatus.DISPATCHED
        }) {
            assertThat(ServiceRefundRules.linked(s, ServiceRefundRules.NEVER, Responsibility.BUYER))
                    .isEqualTo(Linked.CANCEL_AND_REFUND);
        }
    }

    @Test
    void inProgressOrEndedServiceIsLeftAlone() {
        assertThat(ServiceRefundRules.linked(WorkOrderStatus.IN_PROGRESS, null, Responsibility.SELLER))
                .isEqualTo(Linked.NONE);
        assertThat(ServiceRefundRules.linked(WorkOrderStatus.FAILED, ServiceRefundRules.ALWAYS, Responsibility.SELLER))
                .isEqualTo(Linked.NONE);
        assertThat(ServiceRefundRules.linked(WorkOrderStatus.CANCELLED, null, Responsibility.SELLER))
                .isEqualTo(Linked.NONE);
    }

    @Test
    void completedFollowsTheSnapshotRule() {
        assertThat(ServiceRefundRules.linked(WorkOrderStatus.COMPLETED, null, Responsibility.SELLER))
                .isEqualTo(Linked.REFUND_COMPLETED);
        assertThat(ServiceRefundRules.linked(WorkOrderStatus.COMPLETED, null, Responsibility.BUYER))
                .isEqualTo(Linked.NONE);
        assertThat(ServiceRefundRules.linked(
                        WorkOrderStatus.COMPLETED, ServiceRefundRules.ALWAYS, Responsibility.BUYER))
                .isEqualTo(Linked.REFUND_COMPLETED);
        assertThat(ServiceRefundRules.linked(
                        WorkOrderStatus.COMPLETED, ServiceRefundRules.NEVER, Responsibility.SELLER))
                .isEqualTo(Linked.NONE);
    }

    @Test
    void linkedQuantityFollowsReturnedUnits() {
        assertThat(ServiceRefundRules.linkedQuantity(BigDecimal.ONE, BigDecimal.TWO))
                .isEqualByComparingTo("1");
        assertThat(ServiceRefundRules.linkedQuantity(BigDecimal.TWO, BigDecimal.ONE))
                .isEqualByComparingTo("1");
    }
}
