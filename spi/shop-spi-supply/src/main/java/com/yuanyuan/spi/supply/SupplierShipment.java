package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 供应商的一个运单。
 *
 * @param trackingNo 运单号
 * @param carrierName 供应商给的承运商名称（平台按映射表转成平台承运商编码）
 * @param previousTrackingNo 被替换的旧运单号（没有时为空串）
 * @param lines 运单里的行（供应商不给明细时为空表，表示整单）
 * @param shippedAt 发货时间（未知为 null）
 * @param attributes 供应商专属字段
 */
public record SupplierShipment(
        String trackingNo,
        String carrierName,
        String previousTrackingNo,
        List<ShippedLine> lines,
        Instant shippedAt,
        Map<String, String> attributes) {

    public SupplierShipment {
        Models.text(trackingNo, "shipment.trackingNo");
        carrierName = Models.orEmpty(carrierName);
        previousTrackingNo = Models.orEmpty(previousTrackingNo);
        lines = Models.list(lines);
        attributes = Models.attrs(attributes);
    }
}
