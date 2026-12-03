package com.yuanyuan.invoice.api;

import java.util.List;

/** 后台开票处理（web-admin /api/admin/v1/invoices）：查看、失败重试、服务商不支持红冲时人工回填红票。抬头与税号掩码。 */
public interface InvoiceAdminApi {

    /** status 为空 = 全部；orderNo 非空时只查该子单。新的在前，最多 limit 条（1–200）。 */
    List<InvoiceView> list(InvoiceStatus status, String orderNo, int limit);

    /** @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND */
    InvoiceView get(String orderNo);

    /**
     * 重试 FAILED 的申请：查询超时的记录继续查询；其他原因（服务商拒绝、配置缺失）按当前应开金额重新提交（新请求号）。
     *
     * @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND、INVOICE_NOT_RETRYABLE
     */
    InvoiceView retry(String orderNo, long operatorId);

    /**
     * 服务商不支持红冲（RED_MANUAL）时，运营在服务商后台红冲后回填红票号码；之后按剩余金额重开。
     *
     * @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND、INVOICE_NOT_MANUAL_RED、INVOICE_RED_NO_INVALID
     */
    InvoiceView confirmManualRed(String recordNo, String redInvoiceNo, long operatorId);
}
