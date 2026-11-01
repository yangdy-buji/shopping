package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 发券（领取、发放、兑换码、赔付券）：通知按 sendNotice 与营销同意发邮件，券面信息为邮件补充（变更 #27）。bizNo = couponId。
 *
 * @param source CouponSource 名称
 * @param purpose MARKETING / COMPENSATION
 * @param faceValue PERCENT_OFF 为空
 */
public record CouponIssued(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long couponId,
        long templateId,
        long buyerId,
        String source,
        String purpose,
        String name,
        Money faceValue,
        BigDecimal percentOff,
        Money threshold,
        Instant validTo,
        boolean sendNotice)
        implements DomainEvent {}
