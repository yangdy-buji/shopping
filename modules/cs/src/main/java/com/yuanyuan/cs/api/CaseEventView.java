package com.yuanyuan.cs.api;

import java.time.Instant;

/**
 * 工单时间线；visibleTo = INTERNAL / REQUESTER / SELLER / ALL（买家端只返回含 REQUESTER 的）。content 为备注或摘要，不存外部对话全文。
 */
public record CaseEventView(
        String eventType,
        String actorType,
        Long actorId,
        String content,
        String conversationRef,
        String visibleTo,
        Instant at) {}
