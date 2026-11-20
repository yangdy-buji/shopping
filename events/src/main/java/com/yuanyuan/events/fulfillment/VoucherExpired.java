package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 服务券到期（每日扫描，变更 iteration-5 #6）。bizNo = voucherNo。
 * autoRefund = true（退款策略 EXPIRE_AUTO_REFUND 且有未用次数）：售后建系统仅退款（system_trigger = VOUCHER_EXPIRED）退未用次数；
 * 否则未用次数直接作废。订阅：aftersale、trade（虚拟子单完成判定）、notification。
 *
 * @param unusedUses 到期时未用、未退的次数
 * @param refundPolicy ANYTIME / EXPIRE_AUTO_REFUND / NON_REFUNDABLE
 */
public record VoucherExpired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        long itemId,
        long buyerId,
        int unusedUses,
        String refundPolicy,
        boolean autoRefund,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public VoucherExpired {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
