package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.List;

/**
 * 运单的追踪视图。
 *
 * @param trackingNo 运单号
 * @param carrierName 供应商给的承运商名称
 * @param status 标准状态
 * @param rawStatus 原始状态码
 * @param events 轨迹（按时间升序）
 * @param deliveredAt 签收时间（未签收为 null）
 */
public record TrackingView(
        String trackingNo,
        String carrierName,
        TrackingStatus status,
        String rawStatus,
        List<TrackingEvent> events,
        Instant deliveredAt) {

    public TrackingView {
        Models.text(trackingNo, "tracking.trackingNo");
        carrierName = Models.orEmpty(carrierName);
        Models.required(status, "tracking.status");
        rawStatus = Models.orEmpty(rawStatus);
        events = Models.list(events);
    }
}
