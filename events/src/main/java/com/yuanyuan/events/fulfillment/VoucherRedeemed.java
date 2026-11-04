package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 服务券核销（变更 iteration-5 #5）。bizNo = redemptionNo。订阅：trade（券全部到终态时完成虚拟子单）、notification（“已核销 n 次，剩余 m 次”）、
 * 评价（firstRedemption = true 时生成评价资格，随评价切片）。
 *
 * @param remainingUses 本券剩余可用次数（不含冻结中）
 * @param firstRedemption 本券此前未核销过
 */
public record VoucherRedeemed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        long itemId,
        long buyerId,
        long sellerId,
        String redemptionNo,
        int uses,
        int remainingUses,
        long storeId,
        boolean firstRedemption)
        implements DomainEvent {}
