package com.yuanyuan.cs.api;

import java.time.Instant;

/**
 * 工单列表行（买家“我的服务单”、管理后台统一队列共用）。
 */
public record CaseSummaryView(
        String caseNo,
        CaseType type,
        String subType,
        String subject,
        CaseStatus status,
        Priority priority,
        CaseChannel channel,
        String orderNo,
        String aftersaleNo,
        Long assigneeId,
        Instant slaFirstResponseAt,
        Instant slaResolveAt,
        Instant createdAt,
        int escalationLevel,
        Instant firstRespondedAt) {

    /** 追加 firstRespondedAt 前的构造器。 */
    public CaseSummaryView(
            String caseNo,
            CaseType type,
            String subType,
            String subject,
            CaseStatus status,
            Priority priority,
            CaseChannel channel,
            String orderNo,
            String aftersaleNo,
            Long assigneeId,
            Instant slaFirstResponseAt,
            Instant slaResolveAt,
            Instant createdAt,
            int escalationLevel) {
        this(
                caseNo,
                type,
                subType,
                subject,
                status,
                priority,
                channel,
                orderNo,
                aftersaleNo,
                assigneeId,
                slaFirstResponseAt,
                slaResolveAt,
                createdAt,
                escalationLevel,
                null);
    }

    /** 追加 escalationLevel 前的构造器。 */
    public CaseSummaryView(
            String caseNo,
            CaseType type,
            String subType,
            String subject,
            CaseStatus status,
            Priority priority,
            CaseChannel channel,
            String orderNo,
            String aftersaleNo,
            Long assigneeId,
            Instant slaFirstResponseAt,
            Instant slaResolveAt,
            Instant createdAt) {
        this(
                caseNo,
                type,
                subType,
                subject,
                status,
                priority,
                channel,
                orderNo,
                aftersaleNo,
                assigneeId,
                slaFirstResponseAt,
                slaResolveAt,
                createdAt,
                0);
    }
}
