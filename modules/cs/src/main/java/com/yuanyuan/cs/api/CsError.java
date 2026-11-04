package com.yuanyuan.cs.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 客服模块错误码（前缀 CS_，已登记）；设计点名的码在前（CS_COMPENSATION_*），其余按需最小集（变更 iteration-3 #32）。 */
public enum CsError implements ErrorCode {
    /** 审批人为发起人，或第 3 级两名复核人相同。 */
    CS_COMPENSATION_APPROVER_INVALID(ErrorCategory.FORBIDDEN, "You can't approve this compensation."),
    /** 审批人额度不足。 */
    CS_COMPENSATION_LEVEL_EXCEEDED(ErrorCategory.FORBIDDEN, "This compensation needs a higher approval level."),
    /** 赔付单状态不允许该操作。 */
    CS_COMPENSATION_STATE(ErrorCategory.CONFLICT, "This compensation can't be changed right now."),
    /** 赔付券已使用、部分使用或过期，不能改人工打款。 */
    CS_COMPENSATION_SWITCH_DENIED(ErrorCategory.BUSINESS_RULE, "This coupon can no longer be switched to a payout."),
    CS_COMPENSATION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Compensation not found."),
    /** 工单不存在或不属于当前买家。 */
    CS_CASE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Case not found."),
    /** 工单状态迁移不允许。 */
    CS_CASE_STATE(ErrorCategory.CONFLICT, "This case can't be changed right now."),
    /** 关联订单不属于该买家。 */
    CS_ORDER_NOT_OWNED(ErrorCategory.NOT_FOUND, "Order not found."),
    /** 结案 7 天后评价，或重开超过 7 天。 */
    CS_WINDOW_CLOSED(ErrorCategory.BUSINESS_RULE, "This action is no longer available for this case."),
    /** 外部客服工具侧栏请求验签失败。 */
    CS_SIDEBAR_SIGNATURE_INVALID(ErrorCategory.UNAUTHENTICATED, "Invalid signature."),
    /** 反通知等待期未届满，不能恢复（迭代 5 切片 5D）。 */
    CS_RESTORE_NOT_DUE(ErrorCategory.BUSINESS_RULE, "The waiting period has not ended yet."),
    /** 权利人已告知起诉，只能维持下架。 */
    CS_RESTORE_BLOCKED(
            ErrorCategory.BUSINESS_RULE, "The rights holder has filed a court action. The listing must stay down."),
    /** 下架的商品全部失败（不存在或已封禁）。 */
    CS_TAKEDOWN_FAILED(ErrorCategory.BUSINESS_RULE, "None of the listings could be taken down.");

    private final ErrorCategory category;
    private final String message;

    CsError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
