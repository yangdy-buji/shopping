package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 服务券到期前提醒（默认提前 7 天，每张券只发一次；变更 iteration-5 #6）。bizNo = voucherNo。订阅：notification（VOUCHER_EXPIRY）。 */
public record VoucherExpiring(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        long buyerId,
        int remainingUses,
        Instant validTo)
        implements DomainEvent {}
