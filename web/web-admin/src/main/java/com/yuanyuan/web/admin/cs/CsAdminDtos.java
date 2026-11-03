package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 客服工作台与赔付单的请求 / 响应（JSON 中 id 与金额以字符串收发；record 以 Cs 前缀命名，避免 OpenAPI schema 重名）。 */
final class CsAdminDtos {

    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private CsAdminDtos() {}

    record CsMoney(String amount, String currency) {
        static CsMoney of(Money m) {
            return m == null
                    ? null
                    : new CsMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record CsCaseItem(
            String caseNo,
            String type,
            String subType,
            String subject,
            String status,
            String priority,
            String channel,
            String orderNo,
            String aftersaleNo,
            String assigneeId,
            Instant slaFirstResponseAt,
            Instant slaResolveAt,
            Instant createdAt) {
        static CsCaseItem of(CaseSummaryView v) {
            return new CsCaseItem(
                    v.caseNo(),
                    v.type().name(),
                    v.subType(),
                    v.subject(),
                    v.status().name(),
                    v.priority().name(),
                    v.channel().name(),
                    v.orderNo(),
                    v.aftersaleNo(),
                    v.assigneeId() == null ? null : String.valueOf(v.assigneeId()),
                    v.slaFirstResponseAt(),
                    v.slaResolveAt(),
                    v.createdAt());
        }
    }

    record CsCasePage(List<CsCaseItem> items, long total, int page, int size) {}

    record CsTimelineItem(
            String eventType,
            String actorType,
            String actorId,
            String content,
            String conversationRef,
            String visibleTo,
            Instant at) {
        static CsTimelineItem of(CaseEventView e) {
            return new CsTimelineItem(
                    e.eventType(),
                    e.actorType(),
                    e.actorId() == null ? null : String.valueOf(e.actorId()),
                    e.content(),
                    e.conversationRef(),
                    e.visibleTo(),
                    e.at());
        }
    }

    record CsCompensationItem(
            String compensationNo,
            String sourceType,
            String sourceNo,
            String type,
            String bearer,
            String caseNo,
            String aftersaleNo,
            String orderNo,
            String userId,
            CsMoney amount,
            String payoutMethod,
            String status,
            int approvalLevel,
            String createdBy,
            String approvedBy,
            String secondApprovedBy,
            String couponId,
            Instant paidAt,
            Instant createdAt) {
        static CsCompensationItem of(CompensationView v) {
            return new CsCompensationItem(
                    v.compensationNo(),
                    v.sourceType().name(),
                    v.sourceNo(),
                    v.type().name(),
                    v.bearer().name(),
                    v.caseNo(),
                    v.aftersaleNo(),
                    v.orderNo(),
                    String.valueOf(v.userId()),
                    CsMoney.of(v.amount()),
                    v.payoutMethod().name(),
                    v.status().name(),
                    v.approvalLevel(),
                    str(v.createdBy()),
                    str(v.approvedBy()),
                    str(v.secondApprovedBy()),
                    str(v.couponId()),
                    v.paidAt(),
                    v.createdAt());
        }
    }

    record CsCompensationPage(List<CsCompensationItem> items, long total, int page, int size) {}

    /** 工单详情 + 侧栏（订单、物流、售后、赔付摘要，个人信息脱敏）。 */
    record CsCaseDetail(
            CsCaseItem summary,
            String requesterType,
            String requesterId,
            String sellerId,
            String resolutionCode,
            String resolutionSummary,
            boolean legalHold,
            List<CsTimelineItem> timeline,
            List<CsCompensationItem> compensations,
            List<String> externalConversations,
            List<String> actions,
            CsSidebar sidebar) {
        static CsCaseDetail of(CaseDetailView d, CsSidebar sidebar) {
            return new CsCaseDetail(
                    CsCaseItem.of(d.summary()),
                    d.requesterType().name(),
                    String.valueOf(d.requesterId()),
                    String.valueOf(d.sellerId()),
                    d.resolutionCode(),
                    d.resolutionSummary(),
                    d.legalHold(),
                    d.timeline().stream().map(CsTimelineItem::of).toList(),
                    d.compensations().stream().map(CsCompensationItem::of).toList(),
                    d.externalConversations(),
                    d.actions(),
                    sidebar);
        }
    }

    /**
     * 侧栏。unavailable 列出取数失败的分区（如 ORDERS、PACKAGES、AFTERSALES），其余分区照常返回。
     *
     * @param buyerEmailMasked 买家邮箱（脱敏）
     */
    record CsSidebar(
            CsCaseItem caseSummary,
            String buyerId,
            String buyerEmailMasked,
            String orderNo,
            String aftersaleNo,
            List<CsSidebarOrder> orders,
            List<CsSidebarAftersale> aftersales,
            List<CsCompensationItem> compensations,
            List<CsTimelineItem> recentEvents,
            List<String> unavailable) {}

    /** @param receiverZip3 收件邮编前 3 位 */
    record CsSidebarOrder(
            String orderNo,
            String parentOrderNo,
            String status,
            String statusText,
            CsMoney payAmount,
            Instant createdAt,
            Instant paidAt,
            String receiverNameMasked,
            String receiverPhoneMasked,
            String receiverState,
            String receiverZip3,
            List<String> itemTitles,
            List<CsSidebarPackage> packages) {}

    record CsSidebarPackage(
            String packageNo,
            String direction,
            String carrierCode,
            String trackingNo,
            String status,
            String trackStatus,
            String latestEvent,
            Instant outboundAt,
            Instant deliveredAt,
            String deliveredZip3,
            boolean signatureObtained,
            boolean deliveryPhotoAvailable) {}

    record CsSidebarAftersale(
            String aftersaleNo,
            String orderNo,
            String type,
            String status,
            String reasonCode,
            CsMoney applyAmount,
            CsMoney refundTotal,
            String refundStatus,
            String firstItemTitle,
            Instant createdAt,
            Instant nodeDeadlineAt) {}

    // ---------------------------------------------------------------- 请求

    record CsAssignRequest(String assigneeId) {}

    record CsTransferRequest(String targetQueue, String reason) {}

    /** @param visibleTo INTERNAL（内部备注，默认）/ REQUESTER / ALL（回复请求方，发邮件提醒） */
    record CsNoteRequest(String content, String visibleTo) {}

    record CsStatusRequest(String target) {}

    record CsResolveRequest(String resolutionCode, String summary) {}

    record CsReasonRequest(String reason) {}

    record CsLinkRequest(String orderNo, String aftersaleNo) {}

    /**
     * 发起赔付（工作台内安抚赔付为主）；requestId 为幂等键（GOODWILL 时即 sourceNo）。
     *
     * @param bearer PLATFORM（默认）/ SELLER
     * @param payoutMethod COUPON（默认）/ MANUAL_PAYOUT
     */
    record CsCompensationRequest(
            String requestId,
            String caseNo,
            String orderNo,
            String userId,
            String type,
            String bearer,
            CsMoney amount,
            String payoutMethod,
            String reason) {}

    record CsApproveRequest(Boolean approved, String comment) {}

    record CsPayoutRequest(String payoutRef) {}

    record CsNoResponse(String no) {}

    record CsApprovalRuleItem(String type, int level, CsMoney maxAmount, String approverRole) {}

    // ---------------------------------------------------------------- 工具

    static String str(Long v) {
        return v == null ? null : String.valueOf(v);
    }

    static Money money(CsMoney m, String field) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            throw invalid(
                    field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldRequired", field));
        }
        String a = m.amount().trim();
        if (!AMOUNT.matcher(a).matches()
                || (m.currency() != null && !m.currency().isBlank() && !"USD".equals(m.currency()))) {
            throw invalid(field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.usdAmountFormat"));
        }
        return Money.usd(new BigDecimal(a));
    }

    static long id(String s, String field) {
        try {
            long v = Long.parseLong(s == null ? "" : s.trim());
            if (v <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException e) {
            throw invalid(
                    field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldPositiveId", field));
        }
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw invalid(
                    field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownField", field));
        }
    }

    static BizException invalid(String field, MessageText message) {
        return new BizException(CommonError.COMMON_INVALID_ARGUMENT, message, Map.of("field", field));
    }
}
