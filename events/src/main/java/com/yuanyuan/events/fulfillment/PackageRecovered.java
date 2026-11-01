package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 判丢件后又出现运输或签收轨迹（package → RECOVERED）：售后据此拦截未出库的补发或联系买家；交易解除 PACKAGE_LOST 暂停。履约页“丢件判定与找回”有、§5 未列（变更 #17）。bizNo = packageNo。
 *
 * @param trackStatus TrackStatus 名称
 */
public record PackageRecovered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String deliveryNo,
        String packageNo,
        String trackStatus,
        Instant recoveredAt)
        implements DomainEvent {}
