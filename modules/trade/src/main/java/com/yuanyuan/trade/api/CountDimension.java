package com.yuanyuan.trade.api;

/** 限购计数维度；CARD 在付款确认前（checkPaymentRisk）校验。 */
public enum CountDimension {
    ACCOUNT,
    ADDRESS,
    CARD,
    DEVICE
}
