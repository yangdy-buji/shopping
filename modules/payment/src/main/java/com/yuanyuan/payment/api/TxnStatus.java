package com.yuanyuan.payment.api;

/** 支付尝试状态（设计在 payment.domain，api 视图引用故放 api）。 */
public enum TxnStatus {
    CREATED,
    PROCESSING,
    SUCCEEDED,
    FAILED,
    CANCELED;

    public boolean isFinal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELED;
    }
}
