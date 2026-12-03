package com.yuanyuan.events.invoice;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 蓝票已红冲（中国站 C3-4c，cn-#39）。bizNo = 红票记录号。目前没有消费方（预留给报表）。
 *
 * @param originalInvoiceNo 被冲的蓝票号
 * @param redInvoiceNo 红票号（运营人工回填时为运营录入的号码）
 * @param reason 红冲原因（RETURN 退款、WRONG_ISSUE 换抬头）
 * @param manual 服务商不支持红冲、由运营在服务商后台红冲后回填
 * @param bizCode 子单的业务身份编码
 */
public record InvoiceReversed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long userId,
        String originalInvoiceNo,
        String redInvoiceNo,
        String reason,
        boolean manual,
        String bizCode)
        implements DomainEvent, BizCoded {

    public InvoiceReversed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
