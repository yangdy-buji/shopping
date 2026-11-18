package com.yuanyuan.spi.supply;

/**
 * 供应商拒单的标准原因码（{@link SubmitOutcome.Rejected}，以及 {@code SpiException.businessRejected(code.name(), …)}）。平台按原因码换源、
 * 通知或转人工。
 */
public enum RejectReasonCode {
    OUT_OF_STOCK,
    ADDRESS_UNREACHABLE,
    PRICE_CHANGED,
    PRODUCT_DELISTED,
    OTHER
}
