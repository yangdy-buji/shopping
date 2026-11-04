package com.yuanyuan.fulfillment.api;

/**
 * FTC 延迟通知的结果（买家端与后台展示）：PENDING 待回复；CONSENTED 明确同意；DEEMED 视为同意；DECLINED 买家选择取消；
 * AUTO_CANCELED 未同意到期或商家超期，系统取消；CLOSED 不再有效（已发货、已有更新的通知或已被其他流程关闭）。
 */
public enum DelayNoticeOutcome {
    PENDING,
    CONSENTED,
    DEEMED,
    DECLINED,
    AUTO_CANCELED,
    CLOSED
}
