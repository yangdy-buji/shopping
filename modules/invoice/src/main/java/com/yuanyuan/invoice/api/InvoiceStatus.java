package com.yuanyuan.invoice.api;

/** 开票申请状态（cn-#39）。 */
public enum InvoiceStatus {
    /** 已申请，等子单完成。 */
    PENDING,
    /** 开具或红冲在途。 */
    ISSUING,
    /** 已开具且与当前应开金额、抬头一致。 */
    ISSUED,
    /** 服务商不支持红冲，等运营在服务商后台红冲后回填。 */
    RED_MANUAL,
    /** 开具失败或配置缺失，等运营处理后重试。 */
    FAILED,
    /** 无需开票（全额退款或关闭且没有有效蓝票）。 */
    CANCELED
}
