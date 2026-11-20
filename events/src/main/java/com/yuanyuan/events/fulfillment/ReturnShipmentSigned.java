package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹签收：仅签收地邮编与退货仓一致时发出（不一致或运单号复用时 riskFlag 非空，售后关闭自动验收转人工）。bizNo = aftersaleNo。
 *
 * <p>bizCode：原订单（子单）的业务身份，取退货包裹 order_no 对应履约单上的身份；买家自寄且没有预付退货面单时包裹 order_no 记的是售后单号，
 * 取不到身份，为空串（售后单自己的 aftersale_order.biz_code 不受影响；平台 SPI A8，platform-spi #69）。
 *
 * @param riskFlag DEST_MISMATCH / TRACKING_REUSED，正常为空
 */
public record ReturnShipmentSigned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String packageNo,
        Instant signedAt,
        String signedZip,
        String riskFlag,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ReturnShipmentSigned {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
