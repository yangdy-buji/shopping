package com.yuanyuan.analytics.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 流量分析错误码（前缀 ANA_；平台 SPI 计划 K1）。 */
public enum AnalyticsError implements ErrorCode {
    /** 短链目标不是本站买家站地址（只允许与买家站同协议、同主机、同端口的地址，防开放跳转）。 */
    ANA_TARGET_NOT_ALLOWED(ErrorCategory.INVALID_ARGUMENT, "The link target must be a page on this store."),
    /** 短链不存在。 */
    ANA_SHORT_LINK_NOT_FOUND(ErrorCategory.NOT_FOUND, "The short link was not found.");

    private final ErrorCategory category;
    private final String message;

    AnalyticsError(ErrorCategory category, String message) {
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
