package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 退货包裹轨迹异常（变更 iteration-5 #713）：退货包裹轨迹进入 EXCEPTION（failure / error / cancelled）或 RETURN_TO_SENDER（退回寄件的买家）时发出，
 * 每次状态前进到这两种之一发一次。售后记日志；首扫即退已退款的单立即转客服，未退款的退回发件人转客服，其余由在途超时兜底。bizNo = aftersaleNo。
 * 只带承运商状态码，不带轨迹描述（可能含地址片段）。
 *
 * <p>bizCode：原订单（子单）的业务身份，取退货包裹 order_no 对应履约单上的身份；买家自寄且没有预付退货面单时包裹 order_no 记的是售后单号，
 * 取不到身份，为空串（售后单自己的 aftersale_order.biz_code 不受影响；平台 SPI A8，platform-spi #69）。
 *
 * @param trackStatus EXCEPTION / RETURN_TO_SENDER
 * @param rawCode 承运商原始状态码
 * @param eventTime 承运商事件时间
 */
public record ReturnShipmentException(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String packageNo,
        String trackStatus,
        String rawCode,
        Instant eventTime,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ReturnShipmentException {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
