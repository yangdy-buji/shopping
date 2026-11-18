package com.yuanyuan.channel.open.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 第三方渠道（客服工具）错误码（CHANNEL_ 前缀为渠道模块共用；变更 iteration-3 #32）。 */
public enum ChannelOpenError implements ErrorCode {
    /** 未配置或已停用的客服工具（一期未选定前为桩）。 */
    CHANNEL_OPEN_PROVIDER_UNKNOWN(ErrorCategory.INVALID_ARGUMENT, "This support tool is not configured."),
    /** webhook 或侧栏请求验签失败。 */
    CHANNEL_OPEN_SIGNATURE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Invalid signature."),
    /**
     * 客服工具暂时不可用（接入包被停用、加载失败、调用超时或出错；平台 SPI 计划 M2）：webhook 回 503，外部工具会重投；出站调用由 cs 按失败处理。
     */
    CHANNEL_OPEN_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The support tool is temporarily unavailable.");

    private final ErrorCategory category;
    private final String message;

    ChannelOpenError(ErrorCategory category, String message) {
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
