package com.yuanyuan.aftersale.api;

/** 时间线动作（aftersale_log.action）。 */
public enum AftersaleAction {
    APPLY,
    MODIFY,
    CANCEL,
    APPROVE,
    REJECT,
    NEGOTIATE,
    SUBMIT_RETURN,
    RETURN_SCANNED,
    RETURN_SIGNED,
    INSPECT,
    APPLY_INTERVENE,
    ARBITRATE,
    INTERCEPT_OK,
    INTERCEPT_FAILED,
    REFUND_REQUESTED,
    REFUND_SUCCEEDED,
    REFUND_FAILED,
    DISPUTE_HOLD,
    TIMEOUT,
    CLOSE,
    GIFT_DEDUCTED,
    SERVICE_HOLD,
    SERVICE_RELEASED,
    SERVICE_CANCELLED,
    SERVICE_REDO,
    LINKED_REFUND,
    RESHIP_APPROVED,
    RESHIP_SHIPPED,
    RISK_FLAGGED,
    TRANSFERRED_TO_CS,
    OFFLINE_REFUND,
    /** 预付退货面单生成失败（不可重试或重试用尽，变更 iteration-5 #711）。 */
    RETURN_LABEL_FAILED,
    /** 退货包裹轨迹异常：承运商异常或退回发件人（变更 iteration-5 #713）。 */
    RETURN_EXCEPTION,
    /** 退货在途超时未到仓（变更 iteration-5 #712）。 */
    RETURN_OVERDUE
}
