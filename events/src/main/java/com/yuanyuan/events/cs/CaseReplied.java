package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 客服对请求方可见的回复（visible_to = REQUESTER / ALL；内部备注不发）：通知给买家发“有新回复”邮件。§5 事件目录未列，迭代 3 切片 5 追加
 * （变更 iteration-3 #125）。不带回复正文（正文可能含个人信息），邮件只附工单链接。bizNo = caseNo。
 *
 * @param requesterType BUYER / SELLER / RIGHTS_HOLDER / GUEST
 * @param caseEventId 时间线记录 id（同一工单多次回复各发一封）
 */
public record CaseReplied(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String requesterType,
        long requesterId,
        String channel,
        long caseEventId)
        implements DomainEvent {}
