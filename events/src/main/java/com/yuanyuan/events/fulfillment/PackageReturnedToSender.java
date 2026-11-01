package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 轨迹显示退回发件人：交易写 RETURN_TO_SENDER 暂停；售后只记录并提醒买家，等仓库扫到退回包裹（ReturnToSenderReceived）。bizNo = packageNo。
 */
public record PackageReturnedToSender(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo)
        implements DomainEvent {}
