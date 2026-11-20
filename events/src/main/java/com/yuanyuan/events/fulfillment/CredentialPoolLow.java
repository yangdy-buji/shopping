package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 凭证池可用数低于阈值（分配后判定；同一 offer 每天最多一次）。bizNo = offerId。订阅：notification（运营邮件）。 */
public record CredentialPoolLow(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long sellerId,
        long offerId,
        int available,
        int threshold,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（平台 SPI A8，platform-spi #68）；紧凑构造器把 null 归一为空串。 */
    public CredentialPoolLow {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
