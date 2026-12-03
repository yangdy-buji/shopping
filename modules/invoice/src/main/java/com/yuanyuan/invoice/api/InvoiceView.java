package com.yuanyuan.invoice.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 一个子单的开票申请与开票记录。
 *
 * @param titleName 买家接口为完整名称；后台接口为掩码
 * @param taxNo 买家接口为完整税号；后台接口为掩码
 * @param failReason FAILED 时的原因码（买家接口为空）
 * @param records 开票记录，新的在前（买家接口只含已开具与已红冲的）
 */
public record InvoiceView(
        String orderNo,
        String parentOrderNo,
        InvoiceStatus status,
        boolean company,
        boolean special,
        String titleName,
        String taxNo,
        int titleChanges,
        String failReason,
        Instant createdAt,
        List<RecordView> records) {

    public InvoiceView {
        records = List.copyOf(records);
    }

    /**
     * @param type BLUE / RED
     * @param status SUBMITTING / PROCESSING / ISSUED / FAILED / RED_MANUAL / REVERSED
     * @param amount 价税合计（含税）
     */
    public record RecordView(
            String recordNo,
            String type,
            String originalRecordNo,
            String redReason,
            String status,
            Money amount,
            Money taxAmount,
            String invoiceNo,
            Instant issuedAt,
            String pdfUrl,
            String ofdUrl,
            String reasonCode,
            int attempts,
            Instant nextRetryAt) {}
}
