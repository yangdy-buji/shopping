package com.yuanyuan.cs.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.BuyerToken;
import com.yuanyuan.cs.domain.CaseActionPolicy;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.NoticeRules;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.NoticeRow;
import com.yuanyuan.trade.api.OrderDetailView;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家端“我的服务单”（设计 §4 BuyerCaseApi；买家端页面 20、24）。投诉受理与裁决结果见 {@link ComplaintService}（迭代 5 切片 5D）。
 * 时间线只返回 visible_to 含 REQUESTER 的记录；内部备注与处理人不出现在买家视图。
 */
@Service
class BuyerCaseService implements BuyerCaseApi {

    static final Set<String> INQUIRY_SUBTYPES = Set.of("PRE_SALE", "ORDER_STATUS", "AFTERSALE", "ACCOUNT", "OTHER");
    static final Duration TOKEN_TTL = Duration.ofHours(24);

    private final CaseService cases;
    private final CompensationService comps;
    private final ComplaintService complaints;
    private final NoticeService notices;
    private final CaseQueries queries;
    private final RequesterCaseService requester;
    private final ObjectProvider<SecurityKeys> keys;

    BuyerCaseService(
            CaseService cases,
            CompensationService comps,
            ComplaintService complaints,
            NoticeService notices,
            CaseQueries queries,
            RequesterCaseService requester,
            ObjectProvider<SecurityKeys> keys) {
        this.queries = queries;
        this.requester = requester;
        this.cases = cases;
        this.comps = comps;
        this.complaints = complaints;
        this.notices = notices;
        this.keys = keys;
    }

    @Override
    @Transactional
    public CaseSummaryView createComplaint(CreateComplaintCommand cmd) {
        return complaints.create(cmd);
    }

    @Override
    @Transactional
    public CaseSummaryView createInquiry(CreateInquiryCommand cmd) {
        String requestId = CsSupport.require(cmd.requestId(), "requestId", 64);
        String subType = cmd.subType() == null || cmd.subType().isBlank()
                ? "OTHER"
                : cmd.subType().trim().toUpperCase();
        if (!INQUIRY_SUBTYPES.contains(subType)) {
            throw CsSupport.invalid(
                    "subType", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownInquiryType"));
        }
        String subject = CsSupport.require(cmd.subject(), "subject", 255);
        String content = CsSupport.require(cmd.content(), "content", 2000);
        String orderNo = CsSupport.optional(cmd.orderNo(), "orderNo", 32);
        String parent = null;
        long sellerId = 0;
        if (orderNo != null) {
            OrderDetailView d = cases.ownedOrder(cmd.buyerId(), orderNo);
            parent = d.parentOrderNo();
            sellerId = d.sellerId();
        }
        CaseService.Opened o = cases.open(new CaseService.OpenSpec(
                "WEB:"
                        + com.yuanyuan.common.crypto.Hashes.sha256Hex(cmd.buyerId() + ":" + requestId)
                                .substring(0, 56),
                CaseType.INQUIRY,
                subType,
                CaseChannel.WEB,
                "",
                "",
                RequesterType.BUYER,
                cmd.buyerId(),
                orderNo,
                parent,
                null,
                sellerId,
                Priority.P3,
                "AFTERSALE".equals(subType) ? "AFTERSALE_REVIEW" : "GENERAL",
                subject,
                content,
                CaseVisibility.ALL));
        return CsSupport.summary(o.row());
    }

    @Override
    public PageResult<CaseSummaryView> listMyCases(long buyerId, CaseListQuery query) {
        PageQuery page = query == null || query.page() == null ? new PageQuery(1, 20) : query.page();
        return queries.listByRequester(
                buyerId, query == null ? null : query.statuses(), query == null ? null : query.type(), page);
    }

    @Override
    public CaseDetailView caseDetail(long buyerId, String caseNo) {
        CaseRow r = cases.requireOwned(buyerId, caseNo);
        Instant now = cases.now();
        CaseSummaryView s = CsSupport.summary(r);
        // 买家视图不暴露处理人
        CaseSummaryView buyerSummary = new CaseSummaryView(
                s.caseNo(),
                s.type(),
                s.subType(),
                s.subject(),
                s.status(),
                s.priority(),
                s.channel(),
                s.orderNo(),
                s.aftersaleNo(),
                null,
                s.slaFirstResponseAt(),
                null,
                s.createdAt(),
                0,
                s.firstRespondedAt());
        return new CaseDetailView(
                buyerSummary,
                RequesterType.BUYER,
                buyerId,
                r.sellerId,
                null,
                r.resolutionCode,
                r.resolutionSummary,
                false,
                cases.timeline(caseNo, true),
                CaseType.COMPLAINT.name().equals(r.type) ? complaints.view(r, complaints.find(caseNo)) : null,
                null,
                comps.byUser(buyerId, caseNo),
                List.of(),
                NoticeRules.requesterActions(
                        CaseActionPolicy.buyerActions(
                                CaseStatus.valueOf(r.status),
                                CsSupport.instant(r.resolvedAt),
                                r.satisfaction != null,
                                now),
                        NoticeService.facts(noticeOf(r))));
    }

    private NoticeRow noticeOf(CaseRow r) {
        return CaseType.REPORT.name().equals(r.type) ? notices.find(r.caseNo) : null;
    }

    @Override
    @Transactional
    public void addReply(String requestId, long buyerId, String caseNo, String content, List<String> evidenceFileKeys) {
        String rid = CsSupport.require(requestId, "requestId", 64);
        String text = CsSupport.require(content, "content", 2000);
        CaseRow r = cases.requireOwned(buyerId, caseNo);
        requester.requesterReply(r, rid, text, "BUYER", buyerId, null, true);
    }

    @Override
    @Transactional
    public void withdraw(String requestId, long buyerId, String caseNo) {
        CaseRow r = cases.requireOwned(buyerId, caseNo);
        if (NoticeRules.blocksGenericClose(NoticeService.facts(noticeOf(r)))) {
            // 已下架的举报须由平台恢复或维持后结案（与详情 actions 同一判定）
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "WITHDRAW", r.status));
        }
        requester.withdraw(r, CsSupport.emptyToNull(requestId), buyerId);
    }

    @Override
    @Transactional
    public void rate(long buyerId, String caseNo, int score, String comment) {
        CaseRow r = cases.requireOwned(buyerId, caseNo);
        requester.rate(r, buyerId, score, comment);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Set<String> switchableCompensations(long buyerId, java.util.Collection<String> compensationNos) {
        return comps.switchable(buyerId, compensationNos);
    }

    @Override
    @Transactional
    public void switchCompensationToManual(String requestId, long buyerId, String compensationNo) {
        comps.switchToManual(CsSupport.emptyToNull(requestId), buyerId, compensationNo);
    }

    @Override
    public List<CompensationView> myCompensations(long buyerId, String caseNo) {
        return comps.byUser(buyerId, CsSupport.emptyToNull(caseNo));
    }

    @Override
    public ContactTokenView contactToken(long buyerId, String orderNo) {
        String o = CsSupport.optional(orderNo, "orderNo", 32);
        if (o != null) {
            cases.ownedOrder(buyerId, o);
        }
        Instant exp = cases.now().plus(TOKEN_TTL);
        return new ContactTokenView(BuyerToken.sign(keys.getObject().hmacKey(), buyerId, o, exp), o, exp);
    }

    BuyerToken.Claims verifyToken(String token) {
        return BuyerToken.verify(keys.getObject().hmacKey(), token, cases.now()).orElse(null);
    }
}
