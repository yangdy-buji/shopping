package com.yuanyuan.events.fulfillment;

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
        boolean autoRefund)
        implements DomainEvent {}
