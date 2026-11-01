package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 赔付已发放（发券成功或人工打款登记）：结算按出资方记账（平台或自营承担记 COMPENSATION_EXPENSE / COMPENSATION_COUPON_LIABILITY），通知买家。改发放方式不重发。bizNo = compensationNo。
 *
 * @param bearer PLATFORM / SELLER
 * @param payoutMethod COUPON / MANUAL_PAYOUT
 */
public record CompensationPaid(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String compensationNo,
        String sourceType,
        String sourceNo,
        String caseNo,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String bearer,
        String type,
        Money amount,
        String payoutMethod,
        Long couponId)
        implements DomainEvent {}
