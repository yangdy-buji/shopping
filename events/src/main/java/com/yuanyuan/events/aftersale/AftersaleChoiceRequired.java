package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 系统售后单等买家选择（变更 iteration-5 #321）：LOST_CHOICE 丢件（退款或补发，超时默认退款）、RTS_CHOICE 退回发件人（改地址重发或退款）。
 * 截止时间在建单之后才写入，AftersaleCreated 带不上，所以单发。订阅：notification。bizNo = aftersaleNo。
 *
 * @param choiceNode LOST_CHOICE / RTS_CHOICE
 * @param deadlineAt 超过这个时间按默认处理（退款）
 */
public record AftersaleChoiceRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        String choiceNode,
        Instant deadlineAt,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleChoiceRequired {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public AftersaleChoiceRequired(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            long userId,
            String choiceNode,
            Instant deadlineAt) {
        this(eventId, bizNo, occurredAt, aftersaleNo, orderNo, userId, choiceNode, deadlineAt, "");
    }
}
