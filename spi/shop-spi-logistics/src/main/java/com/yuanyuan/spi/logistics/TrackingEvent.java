package com.yuanyuan.spi.logistics;

import java.time.Instant;

/**
 * 标准化轨迹点。location 只到城市与州；zip 为轨迹点邮编。
 *
 * @param carrierCode 标准承运商码
 * @param signatureObtained / deliveryPhotoAvailable 仅签收事件，供应商回传的布尔事实（不含签收人姓名）
 */
public record TrackingEvent(
        String carrierCode,
        String trackingNo,
        Instant eventTime,
        TrackStatus status,
        String rawCode,
        String description,
        String location,
        String zip,
        boolean signatureObtained,
        boolean deliveryPhotoAvailable) {}
