package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/**
 * FTC 延迟通知已登记待发（delivery_delay_notice 新一条）：通知模块据此发邮件（同意等待 / 取消两个入口）。§5 未列，履约页“发货时效承诺与延迟”有（变更 #16）。bizNo = deliveryNo。
 */
public record DelayNoticeSent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        int seq,
        LocalDate originalShipBy,
        LocalDate newShipBy,
        boolean consentRequired,
        Instant consentDeadlineAt)
        implements DomainEvent {}
