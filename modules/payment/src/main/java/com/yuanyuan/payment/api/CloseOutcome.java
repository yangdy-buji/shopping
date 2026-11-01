package com.yuanyuan.payment.api;

/** tryClose 结果：CLOSABLE 支付单已关闭（或从未发起），交易可关单；PAYING 已支付或有处理中的尝试，交易顺延关单（每次 5 分钟，最多 2 次）。 */
public enum CloseOutcome {
    CLOSABLE,
    PAYING
}
