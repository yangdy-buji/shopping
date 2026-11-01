package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 售后单创建。订阅：notification、report、settlement（二期 HELD）。bizNo = aftersaleNo。
 *
 * @param type AftersaleType 名称
 * @param initiator Initiator 名称
 * @param systemTrigger SYSTEM 发起时的来源，否则为空
 * @param linkedAftersaleNo 服务联动退款时非空
 */
public record AftersaleCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        String parentOrderNo,
        long userId,
        long sellerId,
        String type,
        String initiator,
        String systemTrigger,
        String reasonCode,
        Money applyAmount,
        List<Long> itemIds,
        String linkedAftersaleNo)
        implements DomainEvent {}
