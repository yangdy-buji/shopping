package com.yuanyuan.supply.domain;

/**
 * 采购单状态（供应链页「核心流程」状态图 + 补充的 5 条边，见 {@link PurchaseOrderTransitions}）。库里存名称。
 *
 * <p>主链路：PENDING → SUBMITTING → AWAITING_PAYMENT → ACCEPTED → IN_FULFILLMENT → SHIPPED → DELIVERED；异常：NEEDS_ACTION（人工）、
 * AWAITING_FUNDS（余额不足）、REJECTED（供应商拒单，触发换源）、CANCELLED（作废或取消）。
 */
public enum PurchaseOrderStatus {
    /** 待提交（已落库，等提交循环）。 */
    PENDING,
    /** 提交中（多步下单协议进行中）。 */
    SUBMITTING,
    /** 待付款。 */
    AWAITING_PAYMENT,
    /** 待充值（余额不足，充值后自动重试）。 */
    AWAITING_FUNDS,
    /** 需人工处理（供应商拦截、结果未知且不能反查、请求非法）。 */
    NEEDS_ACTION,
    /** 已受理。 */
    ACCEPTED,
    /** 履约中（供应商仓库开始处理）。 */
    IN_FULFILLMENT,
    /** 已发货（可部分发货）。 */
    SHIPPED,
    /** 已签收。 */
    DELIVERED,
    /** 已取消 / 作废。 */
    CANCELLED,
    /** 供应商拒单。 */
    REJECTED;

    /** 终态：不再推进。 */
    public boolean terminal() {
        return this == DELIVERED || this == CANCELLED || this == REJECTED;
    }

    /** 尚未被供应商受理（受理前可走「付款前取消」）。 */
    public boolean beforeAcceptance() {
        return this == PENDING
                || this == SUBMITTING
                || this == AWAITING_PAYMENT
                || this == AWAITING_FUNDS
                || this == NEEDS_ACTION;
    }

    /** 提交循环会处理的状态（且 next_attempt_at 到期）。 */
    public boolean inSubmitLoop() {
        return this == PENDING || this == SUBMITTING || this == AWAITING_PAYMENT || this == AWAITING_FUNDS;
    }
}
