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
        Instant deadlineAt)
        implements DomainEvent {}
