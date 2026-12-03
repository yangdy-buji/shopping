package com.yuanyuan.spi.invoice;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Objects;

/**
 * 一次开票（或红冲）的结果。
 *
 * @param requestNo 平台请求号
 * @param providerSerialNo 服务商流水号（可空）
 * @param status 状态
 * @param invoiceNo 发票号码（数电票 20 位；开具前为空）
 * @param issuedAt 开票时间（开具前为空）
 * @param total 价税合计（红票为负；开具前可空）
 * @param totalTax 税额合计（同上）
 * @param pdfUrl 版式文件 PDF 地址（可空；服务商有有效期的，平台自己转存）
 * @param ofdUrl OFD 地址（可空）
 * @param failReason 失败原因（服务商原文，不含个人信息；非失败为空）
 */
public record InvoiceResult(
        String requestNo,
        String providerSerialNo,
        InvoiceStatus status,
        String invoiceNo,
        Instant issuedAt,
        Money total,
        Money totalTax,
        String pdfUrl,
        String ofdUrl,
        String failReason) {

    public InvoiceResult {
        Objects.requireNonNull(requestNo, "requestNo");
        Objects.requireNonNull(status, "status");
        if (status == InvoiceStatus.ISSUED && (invoiceNo == null || invoiceNo.isBlank())) {
            throw new IllegalArgumentException("an issued invoice has a number");
        }
    }

    /** 还在开具中。 */
    public static InvoiceResult processing(String requestNo, String providerSerialNo) {
        return new InvoiceResult(
                requestNo, providerSerialNo, InvoiceStatus.PROCESSING, null, null, null, null, null, null, null);
    }
}
