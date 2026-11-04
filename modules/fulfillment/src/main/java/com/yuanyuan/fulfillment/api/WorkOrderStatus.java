package com.yuanyuan.fulfillment.api;

/** 服务工单状态：PENDING_SCHEDULE → SCHEDULED → DISPATCHED → IN_PROGRESS → COMPLETED；未完成可转 FAILED / CANCELLED。 */
public enum WorkOrderStatus {
    PENDING_SCHEDULE,
    SCHEDULED,
    DISPATCHED,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
    CANCELLED;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    /** 未开工，可取消。 */
    public boolean cancellable() {
        return this == PENDING_SCHEDULE || this == SCHEDULED || this == DISPATCHED;
    }
}
