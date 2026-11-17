package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 包裹出库（扫码出库或首次揽收，按 ship_trigger）：通知按包裹发发货邮件（含运单号与预计送达）。§5 事件目录有、履约页“领域事件”漏列（变更 #17）。bizNo = packageNo。
 */
public record PackageShipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        String packageNo,
        String carrierCode,
        String serviceLevel,
        String trackingNo,
        String trackingUrl,
        LocalDate estimatedDeliveryFrom,
        LocalDate estimatedDeliveryTo,
        Instant shippedAt,
        List<PackageLineBrief> lines,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public PackageShipped {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public PackageShipped(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String orderNo,
            String parentOrderNo,
            long buyerId,
            long sellerId,
            String deliveryNo,
            String packageNo,
            String carrierCode,
            String serviceLevel,
            String trackingNo,
            String trackingUrl,
            LocalDate estimatedDeliveryFrom,
            LocalDate estimatedDeliveryTo,
            Instant shippedAt,
            List<PackageLineBrief> lines) {
        this(
                eventId,
                bizNo,
                occurredAt,
                orderNo,
                parentOrderNo,
                buyerId,
                sellerId,
                deliveryNo,
                packageNo,
                carrierCode,
                serviceLevel,
                trackingNo,
                trackingUrl,
                estimatedDeliveryFrom,
                estimatedDeliveryTo,
                shippedAt,
                lines,
                "");
    }
}
