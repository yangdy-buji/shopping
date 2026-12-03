package com.yuanyuan.events.invoice;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 蓝票已开具（中国站 C3-4c，cn-#39）。bizNo = 开票记录号。目前没有消费方（预留给通知买家与报表）；不含抬头与联系方式。
 *
 * @param amount 价税合计（含税）
 * @param special 数电专票
 * @param bizCode 子单的业务身份编码（如 self.vsshop.2c）
 */
public record InvoiceIssued(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long userId,
        String invoiceNo,
        BigDecimal amount,
        BigDecimal taxAmount,
        String currency,
        boolean special,
        Instant issuedAt,
        String bizCode)
        implements DomainEvent, BizCoded {

    public InvoiceIssued {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
