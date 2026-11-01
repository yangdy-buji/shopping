package com.yuanyuan.trade.api;

/** 完成方式：签收 + N、承诺送达上限 + 缓冲、运营代为完成（迭代 3 起）。 */
public enum CompleteType {
    DELIVERED_PLUS_N,
    PROMISE_PLUS_BUFFER,
    OPS
}
