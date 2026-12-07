package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 到账金额与应付不一致（trade-events；全局 review 决定 2，变更 iteration-5 #821）：交易收到 PaySucceeded 时金额或币种与父单应付不符。
 * 交易不推进订单（不发货）、不自动退款——金额不符多半是缺陷或篡改，自动退款会掩盖问题；由人工核对后补差或在“支付与退款”里退款。
 * 订阅：cs（开 P1 系统工单进待办）。bizNo = parentOrderNo；orderNo 为父单下第一张子单（工单关联订单用）；paidAmount 可能为空（事件没带金额）。
 */
public record PayAmountMismatch(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        long sellerId,
        String orderNo,
        String payNo,
        Money expectedAmount,
        Money paidAmount,
        String bizCode)
        implements DomainEvent, BizCoded {
    public PayAmountMismatch {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
