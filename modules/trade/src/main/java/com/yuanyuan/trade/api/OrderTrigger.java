package com.yuanyuan.trade.api;

/** 子单状态迁移的触发，写入 order_log.event。 */
public enum OrderTrigger {
    PAY,
    BUYER_CANCEL,
    PAY_TIMEOUT,
    OPS_CLOSE,
    SHIP,
    AUTO_COMPLETE,
    OPS_COMPLETE,
    CANCEL_AFTER_PAY,
    ALL_REFUNDED,
    MODIFY_ADDRESS,
    POSTPONE_COMPLETION,
    PAUSE_AUTO_COMPLETE,
    RESUME_AUTO_COMPLETE,
    /** 拒付败诉 / 接受后系统取消未出库子单（迭代 4，变更 iteration-4 #130）。 */
    DISPUTE_LOST
}
