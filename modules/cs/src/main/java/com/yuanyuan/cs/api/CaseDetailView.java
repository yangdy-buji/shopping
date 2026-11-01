package com.yuanyuan.cs.api;

import java.util.List;

/**
 * 工单详情；订单、物流与售后摘要不在这里（客服侧栏与工单详情由 web-admin 聚合各模块只读接口，变更 iteration-3 #19）。
 *
 * @param externalConversations provider:ticketId
 */
public record CaseDetailView(
        CaseSummaryView summary,
        RequesterType requesterType,
        long requesterId,
        long sellerId,
        Long offerId,
        String resolutionCode,
        String resolutionSummary,
        boolean legalHold,
        List<CaseEventView> timeline,
        ComplaintView complaint,
        NoticeView notice,
        List<CompensationView> compensations,
        List<String> externalConversations,
        List<String> actions) {}
