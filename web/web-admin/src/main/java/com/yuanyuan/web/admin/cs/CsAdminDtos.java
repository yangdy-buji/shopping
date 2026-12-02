package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.ComplaintView;
import com.yuanyuan.cs.api.NoticeView;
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
            Instant createdAt,
            int escalationLevel) {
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
                    v.createdAt(),
                    v.escalationLevel());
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
            Instant createdAt,
            String payoutRef) {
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
                    v.createdAt(),
                    v.payoutRef());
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
            String offerId,
            CsComplaint complaint,
            CsNotice notice,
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
                    str(d.offerId()),
                    CsComplaint.of(d.complaint()),
                    CsNotice.of(d.notice()),
                    sidebar);
        }
    }

    /** 投诉明细（迭代 5 切片 5D）：dispositions 形如 COMPENSATION:CP…、TAKEDOWN:offerId。 */
    record CsComplaint(
            String target,
            String offerId,
            String reasonCode,
            String description,
            List<String> evidenceUrls,
            String ruling,
            String rulingReason,
            List<String> dispositions,
            String appealStatus,
            Instant ruledAt) {
        static CsComplaint of(ComplaintView v) {
            return v == null
                    ? null
                    : new CsComplaint(
                            v.target().name(),
                            str(v.offerId()),
                            v.reasonCode(),
                            v.description(),
                            v.evidenceUrls(),
                            v.ruling() == null ? null : v.ruling().name(),
                            v.rulingReason(),
                            v.dispositions(),
                            v.appealStatus(),
                            v.ruledAt());
        }
    }

    record CsCounterNotice(
            String statement,
            String materialLocation,
            boolean consentToJurisdiction,
            String signature,
            Instant receivedAt) {}

    /** 举报与侵权通知明细（联系方式不在这里，查看须填理由并记审计）。 */
    record CsNotice(
            String kind,
            List<String> offerIds,
            String description,
            String workDescription,
            List<String> infringingUrls,
            boolean goodFaithStatement,
            boolean accuracyStatement,
            String signature,
            String completeness,
            String stage,
            Instant reviewedAt,
            String reviewReason,
            Instant takenDownAt,
            List<String> takenDownOfferIds,
            CsCounterNotice counterNotice,
            Instant restoreDueAt,
            boolean rightsHolderAction,
            String decisionReason,
            Instant decidedAt) {
        static CsNotice of(NoticeView v) {
            if (v == null) {
                return null;
            }
            NoticeView.CounterNoticeView c = v.counterNotice();
            return new CsNotice(
                    v.kind(),
                    v.offerIds().stream().map(String::valueOf).toList(),
                    v.description(),
                    v.workDescription(),
                    v.infringingUrls(),
                    v.goodFaithStatement(),
                    v.accuracyStatement(),
                    v.signature(),
                    v.completeness(),
                    v.stage().name(),
                    v.reviewedAt(),
                    v.reviewReason(),
                    v.takenDownAt(),
                    v.takenDownOfferIds().stream().map(String::valueOf).toList(),
                    c == null
                            ? null
                            : new CsCounterNotice(
                                    c.statement(),
                                    c.materialLocation(),
                                    c.consentToJurisdiction(),
                                    c.signature(),
                                    c.receivedAt()),
                    v.restoreDueAt(),
                    v.rightsHolderAction(),
                    v.decisionReason(),
                    v.decidedAt());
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

    /**
     * 投诉判定（迭代 5 切片 5D）。ruling = SUPPORT_COMPLAINANT / REJECT；compensation 可空（来源 COMPLAINT_RULING，买家与工单号取自工单）。
     *
     * @param takedownOfferIds 下架的商品（字符串 id，最多 20 个）
     */
    record CsRuleRequest(
            String requestId,
            String ruling,
            String reason,
            List<String> takedownOfferIds,
            CsRuleCompensation compensation) {}

    /**
     * @param type COUNTERFEIT_MULTIPLE / PROMISE_BREACH / GOODWILL / OTHER（默认 OTHER；非安抚一律双人复核）
     * @param bearer PLATFORM（默认）/ SELLER（自营记自营成本）
     * @param amount 与 baseAmount × multiple 二选一
     */
    record CsRuleCompensation(
            String type,
            String bearer,
            CsMoney amount,
            CsMoney baseAmount,
            String multiple,
            String payoutMethod,
            String reason) {}

    record CsNoticeReviewRequest(Boolean complete, String reason) {}

    record CsTakedownRequest(List<String> offerIds) {}

    record CsCounterNoticeRequest(
            String statement,
            String materialLocation,
            String contactName,
            String contactEmail,
            String contactPhone,
            String contactAddress,
            Boolean consentToJurisdiction,
            String signature) {

        @Override
        public String toString() {
            return "CsCounterNoticeRequest[***]";
        }
    }

    /** restore = true 恢复，false 维持下架。 */
    record CsNoticeDecisionRequest(Boolean restore, String reason) {}

    record CsCounterContact(String caseNo, String name, String email, String phone, String address) {}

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
                || (m.currency() != null
                        && !m.currency().isBlank()
                        && !SiteContext.currencyCode().equals(m.currency()))) {
            throw invalid(field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.usdAmountFormat"));
        }
        return Money.of(new BigDecimal(a), SiteContext.currency());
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
