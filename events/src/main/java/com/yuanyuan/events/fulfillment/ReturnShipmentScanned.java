package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹的承运商首次扫描：售后对可信买家与低价商品“首扫即退”（履约页称 ReturnShipmentFirstScan，名称以 §5 为准，变更 #17）。bizNo = aftersaleNo。
 *
 * <p>bizCode：原订单（子单）的业务身份，取退货包裹 order_no 对应履约单上的身份；买家自寄且没有预付退货面单时包裹 order_no 记的是售后单号，
 * 取不到身份，为空串（售后单自己的 aftersale_order.biz_code 不受影响；平台 SPI A8，platform-spi #69）。
 */
public record ReturnShipmentScanned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String carrierCode,
        String trackingNo,
        Instant scannedAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ReturnShipmentScanned {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
