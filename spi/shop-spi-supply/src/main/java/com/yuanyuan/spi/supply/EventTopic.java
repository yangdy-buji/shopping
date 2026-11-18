package com.yuanyuan.spi.supply;

/** 供应商可推送的事件主题；没有推送的由平台轮询。 */
public enum EventTopic {
    PRODUCT,
    VARIANT,
    STOCK,
    ORDER,
    LOGISTIC,
    DISPUTE,
    WALLET
}
