package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 售后单关闭（含撤销、超时、拦截全部失败、驳回后关闭）。订阅：notification、report、user（风控计数）。bizNo = aftersaleNo。
 *
 * @param closeReason CANCELLED / TIMEOUT / INTERCEPT_FAILED / REJECTED / SERVICE_REDONE …
 */
public record AftersaleClosed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        String closeReason)
        implements DomainEvent {}
