package com.yuanyuan.fulfillment.api;

/** 延迟通知回复的来源（合规留痕，delivery_delay_notice.response_source）：登录态、邮件签名链接、系统结算（视为同意 / 到期）。 */
public enum DelayResponseSource {
    BUYER_LOGIN,
    EMAIL_LINK,
    SYSTEM
}
