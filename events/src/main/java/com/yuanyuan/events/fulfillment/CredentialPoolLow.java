package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 凭证池可用数低于阈值（分配后判定；同一 offer 每天最多一次）。bizNo = offerId。订阅：notification（运营邮件）。 */
public record CredentialPoolLow(
        String eventId, String bizNo, Instant occurredAt, long sellerId, long offerId, int available, int threshold)
        implements DomainEvent {}
