package com.yuanyuan.events.promotion;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 整单全额退款后券返还为可用（营销“退款规则”）；通知可选提醒、报表计实际优惠成本。§5 未列（变更 #27）。bizNo = couponId。
 */
public record CouponReturned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long couponId,
        long buyerId,
        String parentOrderNo,
        String aftersaleNo,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为触发返还的售后单所属子单的身份（取自 AftersaleRefunded.bizCode，不是父单公共祖先；平台 SPI A9，platform-spi #71）；紧凑构造器把 null（A9 之前登记的旧事件）归一为空串。 */
    public CouponReturned {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
