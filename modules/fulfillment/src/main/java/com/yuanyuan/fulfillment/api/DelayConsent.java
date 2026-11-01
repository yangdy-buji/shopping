package com.yuanyuan.fulfillment.api;

/** FTC 延迟通知的买家同意状态（delivery_order.delay_consent）：DEEMED 视为同意（新日期不超过原承诺 30 天且未回复）、EXPRESS 明确同意、DECLINED 选择取消。 */
public enum DelayConsent {
    NONE,
    DEEMED,
    EXPRESS,
    DECLINED
}
