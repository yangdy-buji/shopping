package com.yuanyuan.trade.api;

import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 唯一的可执行操作判定（专题“交易状态机与钱货一致性”§4、§5；交易流程定制）：展示（{@link OrderActionCalculator}）与执行共用，
 * 领域命令执行前再调 {@link #check}，接口层不另写一套。
 */
public interface OrderActionPolicy {

    /** @param actionCode 见 {@link OrderActionCodes} */
    ActionView evaluate(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now);

    /** 不允许时抛 TRADE_ACTION_NOT_ALLOWED，原因同 evaluate。 */
    void check(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now);

    /**
     * 判定所需的订单事实。迭代 2 交易流程定制未启用：flowCode 固定内置实物流程，stageActions 为该流程当前阶段的默认白名单。
     *
     * @param stageActions 当前阶段配置的可执行动作（按查看方），计算以它为白名单再叠加订单事实
     * @param packageOutbound 任一发货单已出库（迭代 3 起有值）
     * @param autoCompleteAt 自动完成时间（迭代 3 起有值）
     * @param pickupCancelLock 自提单买家现在不能自己取消的原因 CUTOFF / OVERDUE（来自履约，cn-#148）；可以取消或不是自提为 null
     * @param services 服务行的工单状态与可执行判定（迭代 6 切片 6A，来自履约）
     */
    record OrderActionContext(
            OrderStatus status,
            String flowCode,
            String stage,
            Map<Viewer, Set<String>> stageActions,
            FulfillmentType fulfillmentType,
            int addressChangeCount,
            int addressVersion,
            boolean disputeHold,
            boolean packageOutbound,
            Instant payDeadline,
            Instant autoCompleteAt,
            boolean autoCompleteHeld,
            Instant aftersaleDeadline,
            boolean hasOpenAftersale,
            boolean hasReceipt,
            List<ServiceActionHint> services,
            String pickupCancelLock) {}

    /**
     * @param workOrderStatus 履约 WorkOrderStatus：PENDING_SCHEDULE / SCHEDULED / DISPATCHED / IN_PROGRESS / COMPLETED / FAILED / CANCELLED
     * @param bookable 履约判定：买家现在可预约
     * @param reschedulable 履约判定：买家现在可自助改约（上门前 24 小时以上）
     */
    record ServiceActionHint(long itemId, String workOrderStatus, boolean bookable, boolean reschedulable) {}
}
