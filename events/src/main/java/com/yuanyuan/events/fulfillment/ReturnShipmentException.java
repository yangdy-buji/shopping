package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹轨迹异常（变更 iteration-5 #713）：退货包裹轨迹进入 EXCEPTION（failure / error / cancelled）或 RETURN_TO_SENDER（退回寄件的买家）时发出，
 * 每次状态前进到这两种之一发一次。售后记日志；首扫即退已退款的单立即转客服，未退款的退回发件人转客服，其余由在途超时兜底。bizNo = aftersaleNo。
 * 只带承运商状态码，不带轨迹描述（可能含地址片段）。
 *
 * @param trackStatus EXCEPTION / RETURN_TO_SENDER
 * @param rawCode 承运商原始状态码
 * @param eventTime 承运商事件时间
 */
public record ReturnShipmentException(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String packageNo,
        String trackStatus,
        String rawCode,
        Instant eventTime)
        implements DomainEvent {}
