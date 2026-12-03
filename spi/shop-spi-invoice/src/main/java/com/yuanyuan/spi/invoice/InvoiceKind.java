package com.yuanyuan.spi.invoice;

/** 发票种类（全面数字化的电子发票）。 */
public enum InvoiceKind {
    /** 数电普票。 */
    DIGITAL_ORDINARY,
    /** 数电专票（买方须是单位且带税号；服务商须声明 {@link InvoiceCapability#SPECIAL}）。 */
    DIGITAL_SPECIAL
}
