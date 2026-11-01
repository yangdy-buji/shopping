package com.yuanyuan.channel.payment.api;

/** 保存支付方式的用途；一期一次性购买为空（不保存）。 */
public enum SetupFutureUsage {
    ON_SESSION,
    OFF_SESSION
}
