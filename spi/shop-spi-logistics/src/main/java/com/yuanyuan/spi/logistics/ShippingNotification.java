package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;
import java.util.List;

/**
 * @param providerEventId 供应商事件 id（平台收件箱去重键）
 * @param costAdjustment 承运商复核补收（COST_ADJUSTMENT），否则为空
 * @param testMode 供应商的测试模式事件（是否丢弃由平台决定）
 */
public record ShippingNotification(
        NotificationKind kind,
        String providerEventId,
        String eventType,
        String providerShipmentId,
        List<TrackingEvent> events,
        Money costAdjustment,
        VoidStatus voidStatus,
        boolean testMode) {

    public ShippingNotification {
        events = events == null ? List.of() : List.copyOf(events);
    }
}
