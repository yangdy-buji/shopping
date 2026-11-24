package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 仓库扫到退回包裹：售后建 SYSTEM 仅退款单（地址原因可选免费重发），商品按可售状态回补。直发包裹退回的是供应商，平台仓扫不到，承运商轨迹报
 * 退回发件人时由履约自动登记并发本事件（warehouseId 为供应商虚拟仓，售后据此不回补库存；平台 SPI S11，platform-spi #921）。bizNo = packageNo。
 *
 * @param returnReason ADDRESS / REFUSED / UNCLAIMED / OTHER
 */
public record ReturnToSenderReceived(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String deliveryNo,
        String packageNo,
        long warehouseId,
        List<LineQuantity> lines,
        String returnReason,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ReturnToSenderReceived {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
