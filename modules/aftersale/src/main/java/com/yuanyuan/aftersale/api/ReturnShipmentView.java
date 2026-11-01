package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退货物流与验收。
 *
 * @param shipBy 寄回截止（批准后 30 天）
 */
public record ReturnShipmentView(
        ReturnMethod method,
        String carrierCode,
        String trackingNo,
        String labelUrl,
        String qrCodeUrl,
        Money labelFee,
        Instant shipBy,
        Instant shippedAt,
        Instant signedAt,
        InspectResult inspectResult,
        String inspectRemark) {}
