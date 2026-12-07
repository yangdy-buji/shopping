package com.yuanyuan.web.buyer.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.ComplaintTarget;
import com.yuanyuan.cs.api.ComplaintView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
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
 * 投诉（迭代 5 切片 5D）：订单内发起投诉（原因、对象、描述、证据），证据经预签名 PUT 上传到 cs/complaint/{买家}/ 前缀；服务单详情带裁决结果。
 */
@Tag(name = "buyer-cs")
@RestController
@RequestMapping("/api/buyer/v1/cs")
class CaseController {

    /** 投诉证据：照片或视频，≤ 20MB（与售后凭证同口径）。 */
    static final Set<String> EVIDENCE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "video/mp4");

    static final long MAX_EVIDENCE_BYTES = 20L * 1024 * 1024;

    private final BuyerCaseApi cases;
    private final ObjectProvider<ObjectStorage> storage;

    CaseController(BuyerCaseApi cases, ObjectProvider<ObjectStorage> storage) {
        this.cases = cases;
        this.storage = storage;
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
            Instant createdAt,
            Instant expectedReplyBy) {
        /** expectedReplyBy：还没有坐席回复时的预计回复时间（首次响应截止，高峰档已放宽；客服 §6，变更 iteration-5 #493）。已过时不给：不做做不到的承诺。 */
        static CaseItem of(CaseSummaryView v) {
            boolean waitingFirstReply = v.firstRespondedAt() == null
                    && ("NEW".equals(v.status().name())
                            || "ASSIGNED".equals(v.status().name()));
            return new CaseItem(
                    v.caseNo(),
                    v.type().name(),
                    v.subType(),
                    v.subject(),
                    v.status().name(),
                    v.orderNo(),
                    v.createdAt(),
                    waitingFirstReply
                                    && v.slaFirstResponseAt() != null
                                    && v.slaFirstResponseAt().isAfter(Instant.now())
                            ? v.slaFirstResponseAt()
                            : null);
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
        /** @param switchable 能否改人工打款：由 cs 模块按与执行相同的判定给出（BuyerCaseApi.switchableCompensations） */
        static CaseCompensation of(CompensationView v, java.util.Set<String> switchable) {
            return new CaseCompensation(
                    v.compensationNo(),
                    CaseMoney.of(v.amount()),
                    v.payoutMethod().name(),
                    v.status().name(),
                    v.paidAt(),
                    switchable.contains(v.compensationNo()));
        }
    }

    /** 投诉明细（买家视图）：ruling = SUPPORT_COMPLAINANT / REJECT，未裁决为空；处置细节不对买家展示。 */
    record CaseComplaint(
            String target,
            String offerId,
            String reasonCode,
            String description,
            List<String> evidenceUrls,
            String ruling,
            String rulingReason,
            Instant ruledAt) {
        static CaseComplaint of(ComplaintView v) {
            return v == null
                    ? null
                    : new CaseComplaint(
                            v.target().name(),
                            v.offerId() == null ? null : String.valueOf(v.offerId()),
                            v.reasonCode(),
                            v.description(),
                            v.evidenceUrls(),
                            v.ruling() == null ? null : v.ruling().name(),
                            v.rulingReason(),
                            v.ruledAt());
        }
    }

    record CaseDetail(
            CaseItem summary,
            String resolutionCode,
            String resolutionSummary,
            List<CaseMessage> messages,
            List<CaseCompensation> compensations,
            CaseComplaint complaint,
            List<String> actions) {
        static CaseDetail of(CaseDetailView d, java.util.Set<String> switchable) {
            return new CaseDetail(
                    CaseItem.of(d.summary()),
                    d.resolutionCode(),
                    d.resolutionSummary(),
                    d.timeline().stream().map(CaseMessage::of).toList(),
                    d.compensations().stream()
                            .map(c -> CaseCompensation.of(c, switchable))
                            .toList(),
                    CaseComplaint.of(d.complaint()),
                    d.actions());
        }
    }

    /**
     * @param target SELLER / OFFER / DELIVERY
     * @param reasonCode QUALITY / COUNTERFEIT / NOT_AS_DESCRIBED / DELIVERY / SERVICE_ATTITUDE / SAFETY / OTHER
     * @param offerId 投诉某件商品时必填（须在订单内）
     * @param evidenceFileKeys evidence-uploads 返回的 fileKey，最多 9 个
     */
    record ComplaintCreateRequest(
            String requestId,
            String orderNo,
            String target,
            String offerId,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys) {}

    record ComplaintUploadRequest(String contentType, Long contentLength) {}

    record ComplaintUpload(String fileKey, String uploadUrl, Instant expiresAt) {}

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

    @Operation(summary = "发起投诉（订单须属于本人；同一订单同一原因已有未结投诉时返回已有工单；幂等键 requestId 或 Idempotency-Key）")
    @BuyerOnly
    @PostMapping("/complaints")
    CaseItem complain(
            @RequestBody ComplaintCreateRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        long buyer = Auth.buyer(http).accountId();
        ComplaintTarget target = req.target() == null || req.target().isBlank() ? null : target(req.target());
        Long offerId = req.offerId() == null || req.offerId().isBlank() ? null : offerId(req.offerId());
        return CaseItem.of(cases.createComplaint(new BuyerCaseApi.CreateComplaintCommand(
                requestId(req.requestId(), key),
                buyer,
                req.orderNo(),
                target,
                offerId,
                req.reasonCode(),
                req.description(),
                req.evidenceFileKeys() == null ? List.of() : req.evidenceFileKeys())));
    }

    @Operation(
            operationId = "createComplaintEvidenceUpload",
            summary = "投诉证据上传：签发对象存储预签名 PUT（照片或视频，≤ 20MB），发起投诉时提交返回的 fileKey")
    @BuyerOnly
    @PostMapping("/complaints/evidence-uploads")
    ComplaintUpload upload(@RequestBody ComplaintUploadRequest req, HttpServletRequest http) {
        long buyer = Auth.buyer(http).accountId();
        if (req == null
                || req.contentType() == null
                || !EVIDENCE_TYPES.contains(req.contentType())
                || req.contentLength() == null
                || req.contentLength() <= 0
                || req.contentLength() > MAX_EVIDENCE_BYTES) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.unsupportedFile"));
        }
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.uploadsAreNotAvailable"));
        }
        String ext = switch (req.contentType()) {
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "video/mp4" -> ".mp4";
            default -> ".jpg";
        };
        // 前缀与 cs 模块校验一致：cs/complaint/{买家}/（cs 只接受、只签名本人前缀下的键）
        String key = "cs/complaint/" + buyer + "/" + UUID.randomUUID() + ext;
        ObjectStorage.PresignedPut put =
                st.presignPut(key, req.contentType(), req.contentLength(), Duration.ofMinutes(10));
        return new ComplaintUpload(key, put.url(), put.expiresAt());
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
        long buyerId = Auth.buyer(http).accountId();
        CaseDetailView d = cases.caseDetail(buyerId, caseNo);
        return CaseDetail.of(d, switchable(buyerId, d.compensations()));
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

    /** 这些赔付里现在能改人工打款的单号；没有赔付时不调用。 */
    private java.util.Set<String> switchable(long buyerId, List<CompensationView> compensations) {
        if (compensations.isEmpty()) {
            return java.util.Set.of();
        }
        return cases.switchableCompensations(
                buyerId,
                compensations.stream().map(CompensationView::compensationNo).toList());
    }

    @Operation(summary = "我的赔付")
    @BuyerOnly
    @GetMapping("/compensations")
    List<CaseCompensation> compensations(HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        List<CompensationView> mine = cases.myCompensations(buyerId, null);
        java.util.Set<String> switchable = switchable(buyerId, mine);
        return mine.stream().map(c -> CaseCompensation.of(c, switchable)).toList();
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

    private static ComplaintTarget target(String s) {
        try {
            return ComplaintTarget.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.complaintTargetInvalid"),
                    Map.of("field", "target"));
        }
    }

    private static Long offerId(String s) {
        try {
            return Long.valueOf(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.offerIdInvalid"),
                    Map.of("field", "offerId"));
        }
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
