package com.yuanyuan.user.api;

/** 同意来源；GPC = 浏览器全局隐私控制信号（Sec-GPC 请求头或 navigator.globalPrivacyControl）。 */
public enum ConsentSource {
    BANNER,
    FORM,
    SIGN_UP,
    CHECKOUT,
    GPC,
    UNSUBSCRIBE_LINK,
    SMS_REPLY
}
