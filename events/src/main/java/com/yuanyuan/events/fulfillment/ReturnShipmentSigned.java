package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹签收：仅签收地邮编与退货仓一致时发出（不一致或运单号复用时 riskFlag 非空，售后关闭自动验收转人工）。bizNo = aftersaleNo。
 *
 * @param riskFlag DEST_MISMATCH / TRACKING_REUSED，正常为空
 */
public record ReturnShipmentSigned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String packageNo,
        Instant signedAt,
        String signedZip,
        String riskFlag)
        implements DomainEvent {}
