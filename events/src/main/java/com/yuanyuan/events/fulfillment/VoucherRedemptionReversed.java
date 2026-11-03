package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 核销撤销（核销员在撤销时限内撤销误操作）。bizNo = redemptionNo。 */
public record VoucherRedemptionReversed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        String redemptionNo,
        int uses,
        long operatorId)
        implements DomainEvent {}
