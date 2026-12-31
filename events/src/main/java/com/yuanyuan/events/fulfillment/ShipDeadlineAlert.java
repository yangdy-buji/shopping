package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 发货期限提醒（中国站，cn-#166）：截止前 24 小时与超期时各一次，同一期限不重复。订阅：notification（运营邮件）。bizNo = deliveryNo，不含买家信息。
 *
 * @param shipBy 当前发货期限
 * @param overdue true = 已超期，false = 24 小时内到期
 */
public record ShipDeadlineAlert(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long sellerId,
        String deliveryNo,
        Instant shipBy,
        boolean overdue,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失归一为空串，与其他履约事件一致。 */
    public ShipDeadlineAlert {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
