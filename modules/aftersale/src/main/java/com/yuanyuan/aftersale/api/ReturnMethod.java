package com.yuanyuan.aftersale.api;

/** 退货方式：PREPAID_LABEL 预付面单、QR_CODE 免打印二维码、BUYER_SELF 买家自寄（运费自理）、RETURNLESS 免退货退款。 */
public enum ReturnMethod {
    PREPAID_LABEL,
    QR_CODE,
    BUYER_SELF,
    RETURNLESS
}
