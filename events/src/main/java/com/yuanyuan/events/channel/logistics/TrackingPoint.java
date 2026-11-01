package com.yuanyuan.events.channel.logistics;

import java.time.Instant;

/**
 * 标准化轨迹点（ChannelTrackingEvent 内）。location 只到城市与州；zip 为轨迹点邮编（退货签收地校验）；不含签收人姓名等个人信息。
 *
 * @param stdStatus StandardTrackStatus 名称（事件库不依赖渠道模块）
 */
public record TrackingPoint(
        Instant eventTime,
        String stdStatus,
        String rawCode,
        String description,
        String location,
        String zip,
        boolean signatureObtained,
        boolean deliveryPhotoAvailable) {}
