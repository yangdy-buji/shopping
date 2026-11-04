package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 数字凭证首次查看（每份凭证只发一次）。bizNo = deliveryNo。订阅：trade（子单全部有效凭证已查看即完成）。只带编号，不含凭证内容。
 *
 * @param allViewed 该子单的全部有效凭证都已查看
 */
public record CredentialViewed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String deliveryNo,
        String orderNo,
        long itemId,
        long buyerId,
        boolean allViewed)
        implements DomainEvent {}
