package com.yuanyuan.trade.api;

/** 自动完成暂停原因（auto_complete_hold.reason）：售后由售后同步 pauseAutoComplete 写入，其余由交易监听事件写入。 */
public enum AutoCompleteHoldReason {
    AFTERSALE,
    LOGISTICS_EXCEPTION,
    RETURN_TO_SENDER,
    PACKAGE_LOST,
    SERVICE_PENDING,
    DISPUTE
}
