package com.yuanyuan.cs.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.util.List;

/**
 * 买家端“我的服务单”（客服 §4 BuyerCaseApi；调用方 web-buyer，buyerId 由接口层从登录态填入）。写接口带 requestId 幂等；工单不属于该买家时 CS_CASE_NOT_FOUND。
 * 迭代 3 新增，实现随切片 5。
 */
public interface BuyerCaseApi {

    /** 投诉：校验订单属于该买家（交易只读）；同一订单同一原因已有未结投诉时返回已有工单。 */
    CaseSummaryView createComplaint(CreateComplaintCommand cmd);

    /** 站内表单咨询；在线会话由外部客服工具回调建立。 */
    CaseSummaryView createInquiry(CreateInquiryCommand cmd);

    PageResult<CaseSummaryView> listMyCases(long buyerId, CaseListQuery query);

    /** 只返回 visible_to 含 REQUESTER 的时间线。 */
    CaseDetailView caseDetail(long buyerId, String caseNo);

    void addReply(String requestId, long buyerId, String caseNo, String content, List<String> evidenceFileKeys);

    void withdraw(String requestId, long buyerId, String caseNo);

    /** 结案后 7 天内评价（1–5），否则 CS_RATE_WINDOW_CLOSED。 */
    void rate(long buyerId, String caseNo, int score, String comment);

    /** 未使用的赔付券改人工打款：先调营销 voidCoupon，成功后赔付单 → PENDING_PAYOUT；券已用或过期抛 CS_COMPENSATION_SWITCH_DENIED；幂等键 requestId。 */
    void switchCompensationToManual(String requestId, long buyerId, String compensationNo);

    /** 买家的赔付单（工单详情与“我的服务单”）。 */
    List<CompensationView> myCompensations(long buyerId, String caseNo);

    record CreateComplaintCommand(
            String requestId,
            long buyerId,
            String orderNo,
            ComplaintTarget target,
            Long offerId,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys) {}

    /** @param subType PRE_SALE / ORDER_STATUS / AFTERSALE / ACCOUNT / OTHER */
    record CreateInquiryCommand(
            String requestId, long buyerId, String subType, String orderNo, String subject, String content) {}

    record CaseListQuery(List<CaseStatus> statuses, CaseType type, PageQuery page) {}
}
