package com.yuanyuan.trade.api;

/** 完成方式：签收 + N、承诺送达上限 + 缓冲、运营代为完成（迭代 3 起）。 */
public enum CompleteType {
    DELIVERED_PLUS_N,
    PROMISE_PLUS_BUFFER,
    OPS,
    /** 虚拟子单权益全部到终态：服务券用完 / 过期结算 / 退完，或凭证全部已查看（迭代 5 切片 5A）。 */
    VIRTUAL_SETTLED,
    /** 数字凭证发放后 N 天（默认 3 天）无售后自动完成。 */
    ISSUED_PLUS_N,
    /** 买家确认收货（中国站，C4-1a，cn-#40）。 */
    BUYER_CONFIRMED
}
