package com.yuanyuan.web.buyer.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家“联系客服 / 我的服务单”（买家端页面 20、24；客服 BuyerCaseApi）：站内咨询、我的工单与对买家可见的时间线、补充回复、撤回、结案后评价、
 * 我的赔付与赔付券改人工打款，以及打开外部客服工具时带上的签名买家令牌。写接口的幂等键为 requestId，缺省取请求头 Idempotency-Key。
 * 投诉（发起投诉）随迭代 5，这里不提供入口。
 */
@Tag(name = "buyer-cs")
@RestController
@RequestMapping("/api/buyer/v1/cs")
class CaseController {

    private final BuyerCaseApi cases;

    CaseController(BuyerCaseApi cases) {
        this.cases = cases;
    }

    record CaseMoney(String amount, String currency) {
        static CaseMoney of(Money m) {
            return m == null
                    ? null
                    : new CaseMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record CaseItem(
            String caseNo,
            String type,
            String subType,
            String subject,
            String status,
            String orderNo,
            Instant createdAt) {
        static CaseItem of(CaseSummaryView v) {
            return new CaseItem(
                    v.caseNo(),
                    v.type().name(),
                    v.subType(),
                    v.subject(),
                    v.status().name(),
                    v.orderNo(),
                    v.createdAt());
        }
    }

    record CasePage(List<CaseItem> items, long total, int page, int size) {}

    /** @param fromSupport true 为客服回复，false 为买家自己的消息或系统记录 */
    record CaseMessage(String eventType, boolean fromSupport, String content, Instant at) {
        static CaseMessage of(CaseEventView e) {
            return new CaseMessage(e.eventType(), "AGENT".equals(e.actorType()), e.content(), e.at());
        }
    }

    record CaseCompensation(
            String compensationNo,
            CaseMoney amount,
            String payoutMethod,
            String status,
            Instant paidAt,
            boolean switchable) {
        static CaseCompensation of(CompensationView v) {
            return new CaseCompensation(
                    v.compensationNo(),
                    CaseMoney.of(v.amount()),
                    v.payoutMethod().name(),
                    v.status().name(),
                    v.paidAt(),
                    "PAID".equals(v.status().name())
                            && "COUPON".equals(v.payoutMethod().name()));
        }
    }

    record CaseDetail(
            CaseItem summary,
            String resolutionCode,
            String resolutionSummary,
            List<CaseMessage> messages,
            List<CaseCompensation> compensations,
            List<String> actions) {
        static CaseDetail of(CaseDetailView d) {
            return new CaseDetail(
                    CaseItem.of(d.summary()),
                    d.resolutionCode(),
                    d.resolutionSummary(),
                    d.timeline().stream().map(CaseMessage::of).toList(),
                    d.compensations().stream().map(CaseCompensation::of).toList(),
                    d.actions());
        }
    }

    /** @param subType PRE_SALE / ORDER_STATUS / AFTERSALE / ACCOUNT / OTHER */
    record CaseCreateRequest(String requestId, String subType, String orderNo, String subject, String content) {}

    record CaseReplyRequest(String requestId, String content) {}

    record CaseRequestIdRequest(String requestId) {}

    record CaseRateRequest(Integer score, String comment) {}

    record CaseContactToken(String token, String orderNo, Instant expiresAt) {}

    @Operation(summary = "提交咨询（站内表单；orderNo 可选，须是本人订单；幂等键 requestId 或 Idempotency-Key）")
    @BuyerOnly
    @PostMapping("/cases")
    CaseItem create(
            @RequestBody CaseCreateRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        long buyer = Auth.buyer(http).accountId();
        return CaseItem.of(cases.createInquiry(new BuyerCaseApi.CreateInquiryCommand(
                requestId(req.requestId(), key), buyer, req.subType(), req.orderNo(), req.subject(), req.content())));
    }

    @Operation(summary = "我的服务单")
    @BuyerOnly
    @GetMapping("/cases")
    CasePage list(
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        long buyer = Auth.buyer(http).accountId();
        List<CaseStatus> st = statuses == null
                ? null
                : statuses.stream().map(CaseController::status).toList();
        PageResult<CaseSummaryView> r = cases.listMyCases(
                buyer, new BuyerCaseApi.CaseListQuery(st, null, new PageQuery(page, Math.min(size, 50))));
        return new CasePage(r.items().stream().map(CaseItem::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "服务单详情（只含对买家可见的记录）")
    @BuyerOnly
    @GetMapping("/cases/{caseNo}")
    CaseDetail detail(@PathVariable String caseNo, HttpServletRequest http) {
        return CaseDetail.of(cases.caseDetail(Auth.buyer(http).accountId(), caseNo));
    }

    @Operation(summary = "补充说明（结案 7 天内回复即重开）")
    @BuyerOnly
    @PostMapping("/cases/{caseNo}/replies")
    void reply(
            @PathVariable String caseNo,
            @RequestBody CaseReplyRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        cases.addReply(requestId(req.requestId(), key), Auth.buyer(http).accountId(), caseNo, req.content(), List.of());
    }

    @Operation(summary = "撤回")
    @BuyerOnly
    @PostMapping("/cases/{caseNo}/withdraw")
    void withdraw(
            @PathVariable String caseNo,
            @RequestBody(required = false) CaseRequestIdRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        cases.withdraw(
                requestId(req == null ? null : req.requestId(), key),
                Auth.buyer(http).accountId(),
                caseNo);
    }

    @Operation(summary = "满意度评价（结案后 7 天内，1–5 分）")
    @BuyerOnly
    @PostMapping("/cases/{caseNo}/rating")
    void rate(@PathVariable String caseNo, @RequestBody CaseRateRequest req, HttpServletRequest http) {
        if (req.score() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.scoreIsRequired"),
                    Map.of("field", "score"));
        }
        cases.rate(Auth.buyer(http).accountId(), caseNo, req.score(), req.comment());
    }

    @Operation(summary = "我的赔付")
    @BuyerOnly
    @GetMapping("/compensations")
    List<CaseCompensation> compensations(HttpServletRequest http) {
        return cases.myCompensations(Auth.buyer(http).accountId(), null).stream()
                .map(CaseCompensation::of)
                .toList();
    }

    @Operation(summary = "未使用的赔付券改为人工打款（券已用、锁定或过期时 CS_COMPENSATION_SWITCH_DENIED）")
    @BuyerOnly
    @PostMapping("/compensations/{no}/switch-to-manual")
    void switchToManual(
            @PathVariable String no,
            @RequestBody(required = false) CaseRequestIdRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        cases.switchCompensationToManual(
                requestId(req == null ? null : req.requestId(), key),
                Auth.buyer(http).accountId(),
                no);
    }

    @Operation(summary = "联系客服令牌（打开外部客服工具时带上；只含买家与订单号，24 小时有效）")
    @BuyerOnly
    @PostMapping("/contact-token")
    CaseContactToken contactToken(@RequestParam(required = false) String orderNo, HttpServletRequest http) {
        BuyerCaseApi.ContactTokenView t = cases.contactToken(Auth.buyer(http).accountId(), orderNo);
        return new CaseContactToken(t.token(), t.orderNo(), t.expiresAt());
    }

    private static String requestId(String body, String header) {
        String v = body != null && !body.isBlank() ? body : header;
        if (v == null || v.isBlank() || v.length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.requestIdMax64"),
                    Map.of("field", "requestId"));
        }
        return v.trim();
    }

    private static CaseStatus status(String s) {
        try {
            return CaseStatus.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.unknownStatus"),
                    Map.of("field", "statuses"));
        }
    }
}
