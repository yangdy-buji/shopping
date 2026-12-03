package com.yuanyuan.spi.invoice;

/** 电子发票能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code InvoiceProviderTck} 校验）。 */
public enum InvoiceCapability {
    /** 开蓝票：数电普票（开票端口）。 */
    ISSUE,
    /** 按开票请求号查询结果（开票端口）。 */
    QUERY,
    /** 数电专票（不对应端口：声明了才可以在请求里用 {@link InvoiceKind#DIGITAL_SPECIAL}）。 */
    SPECIAL,
    /** 全额红冲（红冲端口）。 */
    RED,
    /** 开票结果推送（回调端口）。 */
    CALLBACK
}
