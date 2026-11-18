package com.yuanyuan.spi.supply;

import java.time.Instant;

/**
 * 一条物流轨迹。
 *
 * @param at 时间
 * @param status 标准状态
 * @param description 描述（承运商原文）
 * @param location 地点（城市 / 州，可空）
 */
public record TrackingEvent(Instant at, TrackingStatus status, String description, String location) {

    public TrackingEvent {
        Models.required(at, "tracking.at");
        Models.required(status, "tracking.status");
        description = Models.orEmpty(description);
        location = Models.orEmpty(location);
    }
}
