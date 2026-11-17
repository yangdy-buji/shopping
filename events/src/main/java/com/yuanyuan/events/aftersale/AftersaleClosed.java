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
        String closeReason,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleClosed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public AftersaleClosed(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            long userId,
            String closeReason) {
        this(eventId, bizNo, occurredAt, aftersaleNo, orderNo, userId, closeReason, "");
    }
}
