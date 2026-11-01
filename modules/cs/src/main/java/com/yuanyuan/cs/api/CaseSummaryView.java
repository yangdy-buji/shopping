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
        Instant createdAt) {}
