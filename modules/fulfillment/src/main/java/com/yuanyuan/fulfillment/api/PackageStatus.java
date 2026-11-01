package com.yuanyuan.fulfillment.api;

/** 包裹状态：LABELED 已买面单、OUTBOUND 已出库、VOIDED 已作废、MANUAL 商家配送手工录入、LOST 判定丢件、RECOVERED 丢件后找回（履约“丢件判定与找回”，设计枚举漏列）。 */
public enum PackageStatus {
    LABELED,
    OUTBOUND,
    VOIDED,
    MANUAL,
    LOST,
    RECOVERED
}
