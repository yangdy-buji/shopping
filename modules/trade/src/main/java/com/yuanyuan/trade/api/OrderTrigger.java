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
    /** 买家确认收货（中国站，C4-1a，cn-#40）。 */
    BUYER_CONFIRM_RECEIPT,
    CANCEL_AFTER_PAY,
    ALL_REFUNDED,
    MODIFY_ADDRESS,
    POSTPONE_COMPLETION,
    PAUSE_AUTO_COMPLETE,
    RESUME_AUTO_COMPLETE,
    /** 拒付败诉 / 接受后系统取消未出库子单（迭代 4，变更 iteration-4 #130）。 */
    DISPUTE_LOST,
    /** 撤销最后一次核销后，已完成的虚拟子单退回履约中（变更 iteration-5 #325）。 */
    VOUCHER_REVERSED
}
