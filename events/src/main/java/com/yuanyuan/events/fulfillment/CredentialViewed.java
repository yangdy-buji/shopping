package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 数字凭证首次查看（每份凭证只发一次）。bizNo = deliveryNo。订阅：trade（子单全部有效凭证已查看即完成）。只带编号，不含凭证内容。
 *
 * @param allViewed 该子单的全部有效凭证都已查看
 */
public record CredentialViewed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String deliveryNo,
        String orderNo,
        long itemId,
        long buyerId,
        boolean allViewed,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public CredentialViewed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
