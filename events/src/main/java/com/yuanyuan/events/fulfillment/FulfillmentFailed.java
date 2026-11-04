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
        boolean manualRequired)
        implements DomainEvent {}
