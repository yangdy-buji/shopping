package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 工单超时升级（客服 §6）。订阅方：通知（运营邮箱）。bizNo = caseNo；不带请求人信息与正文。
 *
 * @param level 升级到第几级（1 起）
 * @param notifyRole 策略配置的通知角色 CS_LEAD / CS_MANAGER / LEGAL
 * @param breach FIRST_RESPONSE / RESOLVE
 */
public record CaseSlaEscalated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        int level,
        String notifyRole,
        String breach,
        String queueCode,
        String priority)
        implements DomainEvent {}
