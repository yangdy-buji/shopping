package com.yuanyuan.spi.invoice;

import java.time.Instant;
import java.util.Objects;

/**
 * 全额红冲请求（数电票：服务商按原票开红字确认单、开红票）。部分退款由平台全额红冲后按剩余金额重开蓝票。
 *
 * @param requestNo 红冲请求号，也是幂等键（规则同开票请求号）；红票的结果用它查询
 * @param originalRequestNo 原蓝票的开票请求号
 * @param originalInvoiceNo 原蓝票的发票号码（数电票 20 位）
 * @param reason 红冲原因
 * @param requestedAt 平台发起时间
 */
public record InvoiceRedRequest(
        String requestNo, String originalRequestNo, String originalInvoiceNo, Reason reason, Instant requestedAt) {

    /** 红冲原因（数电红字确认单的冲红原因）。 */
    public enum Reason {
        /** 销货退回（退货退款）。 */
        RETURN,
        /** 开票有误（换抬头重开）。 */
        WRONG_ISSUE,
        /** 服务中止。 */
        SERVICE_STOPPED,
        /** 销售折让（仅退款）。 */
        ALLOWANCE
    }

    public InvoiceRedRequest {
        InvoiceIssueRequest.requireRequestNo(requestNo);
        InvoiceIssueRequest.requireRequestNo(originalRequestNo);
        if (originalInvoiceNo == null || originalInvoiceNo.isBlank()) {
            throw new IllegalArgumentException("original invoice number is required");
        }
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(requestedAt, "requestedAt");
    }
}
