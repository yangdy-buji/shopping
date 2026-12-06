package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 交易已按一笔售后退款更新子单（累加行已退金额与件数、写退款账本）：需要读子单“已退之后”数据的模块订阅它，而不是直接订阅
 * AftersaleRefunded——后者与交易的消费并行，读到的可能还是退款前的子单（cn-#53）。bizNo = orderNo；同一笔售后只发一次。
 *
 * @param aftersaleNo 售后单号
 * @param refundNo 退款单号
 */
public record OrderRefundRecorded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long sellerId,
        String aftersaleNo,
        String refundNo,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为该子单的 biz_code；紧凑构造器把 null 归一为空串。 */
    public OrderRefundRecorded {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
