package com.yuanyuan.analytics.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 流量分析错误码（前缀 ANA_；平台 SPI 计划 K1）。 */
public enum AnalyticsError implements ErrorCode {
    /** 短链目标不是本站买家站地址（只允许与买家站同协议、同主机、同端口的地址，防开放跳转）。 */
    ANA_TARGET_NOT_ALLOWED(ErrorCategory.INVALID_ARGUMENT, "The link target must be a page on this store."),
    /** 短链不存在。 */
    ANA_SHORT_LINK_NOT_FOUND(ErrorCategory.NOT_FOUND, "The short link was not found."),
    /** 问卷：该订单（父单）已答过或已跳过（每单只答一次；K3）。 */
    ANA_SURVEY_ANSWERED(ErrorCategory.CONFLICT, "You have already answered this question for this order."),
    /** 问卷：订单不是本人的（不区分不存在，防枚举订单号）。 */
    ANA_SURVEY_FORBIDDEN(ErrorCategory.FORBIDDEN, "You can't answer this question for this order."),
    /** 问卷：订单未支付或问卷已关闭。 */
    ANA_SURVEY_UNAVAILABLE(ErrorCategory.CONFLICT, "This question isn't available for this order."),
    /** 报表：日期范围不合法（开始晚于结束或超过 366 天）。 */
    ANA_REPORT_RANGE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Choose a date range of up to 366 days.");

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
