package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹的承运商首次扫描：售后对可信买家与低价商品“首扫即退”（履约页称 ReturnShipmentFirstScan，名称以 §5 为准，变更 #17）。bizNo = aftersaleNo。
 */
public record ReturnShipmentScanned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String carrierCode,
        String trackingNo,
        Instant scannedAt)
        implements DomainEvent {}
