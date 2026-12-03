package com.yuanyuan.spi.invoice;

/** 开票（或红冲）结果状态。 */
public enum InvoiceStatus {
    /** 开具中、签章中：稍后再查。 */
    PROCESSING,
    /** 已开具（有发票号码与版式文件地址）。 */
    ISSUED,
    /** 开具失败（{@link InvoiceResult#failReason()}；可改正后用新请求号重开）。 */
    FAILED,
    /** 已作废或已被红冲（服务商侧状态）。 */
    VOIDED;

    public boolean terminal() {
        return this != PROCESSING;
    }
}
