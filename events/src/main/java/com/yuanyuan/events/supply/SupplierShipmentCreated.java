package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 供应商发货（发现运单号，或运单号被替换）。消费方：履约（S6：写包裹、出库、订阅追踪）。bizNo = poNo + ":" + trackingNo。
 *
 * @param carrierCode 平台承运商编码（supply_carrier_mapping）；映射不上为空，供应链已开 CARRIER_UNMAPPED 工单
 * @param previousTrackingNo 被替换的旧运单号；首次发货为空
 * @param lines 本包裹的订单行与平台件数；供应商没给明细时为采购单全部行
 */
public record SupplierShipmentCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String deliveryNo,
        String poNo,
        String orderNo,
        String carrierCode,
        String extCarrierName,
        String trackingNo,
        String previousTrackingNo,
        List<Line> lines,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierShipmentCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }

    public record Line(long itemId, int quantity) {}
}
