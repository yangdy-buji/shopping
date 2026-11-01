package com.yuanyuan.aftersale.api;

/** 发起方；SYSTEM：服务联动退款、退回发件人、丢件、发货超期、商品召回、工单失败、冷静期取消、早期欺诈预警。 */
public enum Initiator {
    BUYER,
    SELLER,
    PLATFORM,
    SYSTEM
}
