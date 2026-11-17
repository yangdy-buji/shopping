package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;

/**
 * 虚拟子单交付失败（如凭证池可用数不足）：manualRequired = false 时履约按退避重试，true 表示重试用尽、转人工处理
 * （变更 iteration-5 #4）。bizNo = orderNo。订阅：trade（订单日志）。error 为错误码，不含个人信息。
 */
public record FulfillmentFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String fulfillmentNo,
        String orderNo,
        long sellerId,
        FulfillmentType type,
        String error,
        int retryCount,
        boolean manualRequired,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public FulfillmentFailed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public FulfillmentFailed(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String fulfillmentNo,
            String orderNo,
            long sellerId,
            FulfillmentType type,
            String error,
            int retryCount,
            boolean manualRequired) {
        this(eventId, bizNo, occurredAt, fulfillmentNo, orderNo, sellerId, type, error, retryCount, manualRequired, "");
    }
}
