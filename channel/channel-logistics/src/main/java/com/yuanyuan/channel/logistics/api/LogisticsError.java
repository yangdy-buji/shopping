package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

public enum LogisticsError implements ErrorCode {
    CHANNEL_ADDRESS_VERIFY_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "We couldn't verify this address right now. Please double-check it."),
    // ---- 迭代 3 追加（变更 iteration-3 #32；CHANNEL_ 前缀为渠道模块共用） ----
    /** 渠道超时、5xx 或熔断：自动打单转人工队列。 */
    CHANNEL_LOGISTICS_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The shipping service is temporarily unavailable."),
    /** 未配置或已停用的 provider。 */
    CHANNEL_LOGISTICS_PROVIDER_UNKNOWN(ErrorCategory.INVALID_ARGUMENT, "This shipping provider is not supported."),
    /** 购买面单被拒（地址无效、余额不足、承运商拒收）；details 带渠道原因，履约映射为 LabelFailReason。 */
    CHANNEL_LOGISTICS_LABEL_REJECTED(ErrorCategory.BUSINESS_RULE, "The shipping label could not be purchased."),
    /** 作废被拒（已扫描或超过可退期限）。 */
    CHANNEL_LOGISTICS_VOID_REJECTED(ErrorCategory.CONFLICT, "The shipping label can no longer be voided."),
    /** webhook 验签失败或时间戳超出容忍窗口。 */
    CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Invalid webhook signature.");

    private final ErrorCategory category;
    private final String message;

    LogisticsError(ErrorCategory category, String message) {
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
