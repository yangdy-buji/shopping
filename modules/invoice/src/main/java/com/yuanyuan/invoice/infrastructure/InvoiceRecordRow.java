package com.yuanyuan.invoice.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** invoice_record 一行（cn-#39）：一次向服务商提交的一张票（蓝 / 红）。 */
public class InvoiceRecordRow {
    public String recordNo;
    public Long requestId;
    public String orderNo;
    public String type;
    public String originalRecordNo;
    public String redReason;
    public Boolean special;
    public Integer titleRev;
    public String status;
    public BigDecimal amount;
    public BigDecimal taxAmount;
    public String currency;
    public String linesJson;
    public String providerSerialNo;
    public String invoiceNo;
    public LocalDateTime issuedAt;
    public String pdfUrl;
    public String ofdUrl;
    public String reasonCode;
    public String detail;
    public Integer attempts;
    public Integer polls;
    public LocalDateTime nextRetryAt;
    public Long operatorId;
    public String redOf;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;

    public boolean blue() {
        return "BLUE".equals(type);
    }
}
