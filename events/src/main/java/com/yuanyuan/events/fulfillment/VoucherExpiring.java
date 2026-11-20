package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 服务券到期前提醒（默认提前 7 天，每张券只发一次；变更 iteration-5 #6）。bizNo = voucherNo。订阅：notification（VOUCHER_EXPIRY）。 */
public record VoucherExpiring(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        long buyerId,
        int remainingUses,
        Instant validTo,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public VoucherExpiring {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
