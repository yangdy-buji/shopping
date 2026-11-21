package com.yuanyuan.web.admin.selection;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.selection.api.SelectionDecisionApi;
import com.yuanyuan.selection.api.SelectionDecisionApi.CandidateWorkspace;
import com.yuanyuan.selection.api.SelectionDecisionApi.DecideCommand;
import com.yuanyuan.selection.api.SelectionDecisionApi.DecisionResult;
import com.yuanyuan.selection.api.SelectionDecisionApi.DecisionView;
import com.yuanyuan.selection.api.SelectionDecisionApi.EvidenceView;
import com.yuanyuan.selection.api.SelectionDecisionApi.FlowStepView;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingPreview;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingView;
import com.yuanyuan.selection.api.SelectionDecisionApi.PriceCheck;
import com.yuanyuan.selection.api.SelectionDecisionApi.RetryCommand;
import com.yuanyuan.selection.api.SelectionDecisionApi.SiblingView;
import com.yuanyuan.selection.api.SelectionQueryApi;
import com.yuanyuan.selection.api.SelectionQueryApi.CandidateDetailView;
import com.yuanyuan.selection.api.SelectionQueryApi.DimensionView;
import com.yuanyuan.selection.api.SelectionQueryApi.FilterHitView;
import com.yuanyuan.selection.api.SelectionQueryApi.PipelineRunView;
import com.yuanyuan.selection.api.SelectionQueryApi.RecommendationView;
import com.yuanyuan.selection.api.TrendSourceAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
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
 * 智能选品 · 今日推荐、候选详情与一键上架（平台 SPI 计划 X3；选品页「人工确认与一键上架」；设计变更 platform-spi #640–#659）。查看
 * {@code selection:read}，生成草稿、决策与重试 {@code selection:manage}（写操作带 Idempotency-Key 并写审计）。雪花 id 一律以字符串输出与接收
 * （JS 数字精度，同供应链后台）。动作网关（N2）合并前「通过并上架」= 人工确认即执行。
 */
@Tag(name = "admin-selection")
@RestController
@RequestMapping("/api/admin/v1/selection")
class SelectionAdminController {

    private final SelectionQueryApi query;
    private final SelectionDecisionApi decisions;
    private final TrendSourceAdminApi sources;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    SelectionAdminController(
            SelectionQueryApi query,
            SelectionDecisionApi decisions,
            TrendSourceAdminApi sources,
            AuditApi audit,
            AdminIdempotency idempotency) {
        this.query = query;
        this.decisions = decisions;
        this.sources = sources;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    // ------------------------------------------------------------------ 输出

    /**
     * @param enabled 总开关 selection.enabled
     * @param listingEnabled 一键上架可用（selection.enabled 与 selection.listing 都打开）
     * @param run 当天流水线运行（没有为空）
     * @param items 今日推荐（已排除有进行中决定的候选），按名次
     */
    record SelTodayResponse(
            boolean enabled,
            boolean listingEnabled,
            LocalDate bizDate,
            PipelineRunView run,
            List<SelRecommendation> items) {}

    record SelRecommendation(
            String candidateId,
            int rank,
            LocalDate bizDate,
            String topicId,
            String topicName,
            String categoryId,
            String title,
            String imageUrl,
            String supplierId,
            String extProductId,
            String extVariantId,
            Money sourceCost,
            Money shippingCost,
            Money landedCost,
            Money floorPrice,
            Money suggestedPrice,
            Money marginAmount,
            BigDecimal marginRate,
            BigDecimal total,
            BigDecimal confidence,
            int sourceCount,
            String scoreVersion,
            List<DimensionView> dimensions,
            String reportStatus,
            String reportStatusKey,
            String outlook,
            String aiRecommendation,
            List<String> notes) {}

    record SelCandidateDetail(
            String candidateId,
            String topicId,
            String topicName,
            String status,
            LocalDate lastBizDate,
            List<FilterHitView> filterHits,
            List<String> notes,
            String costDetailJson,
            SelRecommendation latest,
            String reportJson,
            String verificationJson) {}

    /**
     * @param categoryId 平台叶子类目 id（字符串）
     * @param complianceConfirmed 类目要求合规申报时须为 true：确认无需 Prop 65 警示、非危险品、不含电池
     */
    record SelContent(
            String title,
            List<String> features,
            String description,
            List<String> imageUrls,
            String categoryId,
            String brand,
            Map<String, String> attributes,
            boolean complianceConfirmed) {}

    /** @param complianceFlags 当前类目要求申报的合规项（PROP65 / HAZMAT / BATTERIES），非空时「通过并上架」须勾选确认 */
    record SelPreview(
            SelContent content,
            String draftSource,
            String draftOutcome,
            List<String> complianceFlags,
            String categoryPath,
            List<String> sourceImages,
            Money price,
            int stockCap,
            int maxStockCap,
            Integer deliveryMinDays,
            Integer deliveryMaxDays) {}

    record SelSibling(
            String candidateId,
            String title,
            String imageUrl,
            String supplierId,
            String extProductId,
            String status,
            Money sourceCost,
            Money shippingCost,
            Money suggestedPrice,
            BigDecimal marginRate,
            BigDecimal total,
            Integer rank) {}

    /** @param reasonKey 驳回原因的资源 key（SELECTION_REJECT_REASON.*） */
    record SelDecision(
            String decisionId,
            String candidateId,
            String decision,
            String reasonCode,
            String reasonKey,
            String note,
            String aiRecommendation,
            LocalDate watchUntil,
            String decidedBy,
            Instant decidedAt) {}

    record SelListing(
            String decisionId,
            String candidateId,
            String title,
            Money price,
            int stockCap,
            String status,
            String currentStep,
            String lastError,
            Instant nextRetryAt,
            String sourceProductId,
            String submissionNo,
            String productId,
            String offerId,
            String bindingId,
            Instant listedAt,
            String createdBy,
            Instant createdAt,
            List<FlowStepView> steps) {}

    record SelWorkspace(
            SelCandidateDetail detail,
            List<EvidenceView> evidence,
            List<SelSibling> siblings,
            SelPreview preview,
            SelDecision lastDecision,
            SelListing listing,
            boolean decidable,
            boolean listingEnabled,
            boolean gatewayEnabled,
            String pendingInboxItemId) {}

    /**
     * @param decision 生效的决定；「通过并上架」进了「待我处理」时为空（批准后才生效）
     * @param submission 「通过并上架」经动作网关的提交结果（status：PENDING / EXECUTED 等；观察、驳回为空）
     */
    record SelDecisionResult(SelDecision decision, SelListing listing, SelSubmission submission) {}

    record SelSubmission(String status, String inboxItemId, List<String> errors) {}

    // ------------------------------------------------------------------ 输入

    record SelPriceCheckRequest(Money price) {}

    /**
     * @param decision LIST / WATCH / REJECT
     * @param reasonCode REJECT 必填：LOW_MARGIN / HIGH_RISK / OFF_POSITIONING / SOURCE_QUALITY / OTHER（OTHER 须写 note）
     * @param content LIST 必填：预览里确认的上架内容
     * @param price LIST 必填
     * @param stockCap LIST 必填
     */
    record SelDecideRequest(
            String decision, String reasonCode, String note, SelContent content, Money price, Integer stockCap) {}

    /** @param content 可空：改上架内容后重进（只在发品提交被接受之前） */
    record SelRetryRequest(SelContent content) {}

    // ------------------------------------------------------------------ 接口

    @Operation(operationId = "selectionToday", summary = "今日推荐：按综合分排序（已排除上架中、观察期内、已驳回的候选），带当天流水线运行与开关状态")
    @GetMapping("/today")
    @RequirePermission(Permissions.SELECTION_READ)
    SelTodayResponse today() {
        List<RecommendationView> raw = query.today();
        LocalDate day = decisions.today();
        PipelineRunView run = query.run(day).orElse(null);
        return new SelTodayResponse(
                sources.enabled(),
                decisions.listingEnabled(),
                day,
                run,
                raw.stream().map(SelectionAdminController::rec).toList());
    }

    @Operation(operationId = "selectionCandidate", summary = "候选详情：测算、过滤、AI 报告、信号证据、同主题货源对比、上架预览、最近一次决定与上架进度")
    @GetMapping("/candidates/{candidateId}")
    @RequirePermission(Permissions.SELECTION_READ)
    SelWorkspace candidate(@PathVariable String candidateId) {
        return decisions
                .workspace(id(candidateId))
                .map(SelectionAdminController::workspace)
                .orElseThrow(() -> new BizException(com.yuanyuan.selection.api.SelectionError.SEL_CANDIDATE_NOT_FOUND));
    }

    @Operation(operationId = "selectionPriceCheck", summary = "改价试算：按货源价、运费与当前成本参数重算到手成本与毛利（不落库）")
    @PostMapping("/candidates/{candidateId}/price-check")
    @RequirePermission(Permissions.SELECTION_READ)
    PriceCheck priceCheck(@PathVariable String candidateId, @RequestBody SelPriceCheckRequest req) {
        if (req == null || req.price() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return decisions.priceCheck(id(candidateId), req.price());
    }

    @Operation(operationId = "selectionGenerateDraft", summary = "生成上架文案草稿（AI 写标题、卖点、描述与类目属性；AI 不可用时以货源标题为草稿）")
    @PostMapping("/candidates/{candidateId}/draft")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    SelPreview draft(@PathVariable String candidateId, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        SelPreview v = preview(decisions.generateDraft(id(candidateId), p.accountId()));
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("draftSource", v.draftSource());
        d.put("draftOutcome", v.draftOutcome());
        record(http, p, "SELECTION_DRAFT_GENERATE", "SELECTION_CANDIDATE", candidateId, d);
        return v;
    }

    @Operation(
            operationId = "selectionDecide",
            summary = "决策：通过并上架（按护栏校验后启动可续传流程）/ 观察（7 天后重新出现）/ 驳回（必选原因，同一主题 30 天不再推荐）")
    @PostMapping("/candidates/{candidateId}/decision")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    SelDecisionResult decide(
            @PathVariable String candidateId,
            @RequestBody SelDecideRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long cid = id(candidateId);
        return idempotency.run(
                "admin:" + p.accountId(), "selection.decide", idempotencyKey, req, SelDecisionResult.class, () -> {
                    DecisionResult r = decisions.decide(new DecideCommand(
                            cid,
                            req.decision(),
                            req.reasonCode(),
                            req.note(),
                            req.content() == null ? null : content(req.content()),
                            req.price(),
                            req.stockCap(),
                            p.accountId()));
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("decision", req.decision());
                    if (r.decision() != null) {
                        d.put("decisionId", String.valueOf(r.decision().decisionId()));
                        d.put("reasonCode", r.decision().reasonCode());
                    }
                    if (r.submission() != null) {
                        d.put("gatewayStatus", r.submission().status());
                        d.put("inboxItemId", String.valueOf(r.submission().inboxItemId()));
                    }
                    if (r.listing() != null) {
                        d.put("price", r.listing().price().toPlainString());
                        d.put("stockCap", r.listing().stockCap());
                        d.put("listingStatus", r.listing().status());
                    }
                    record(http, p, "SELECTION_DECIDE", "SELECTION_CANDIDATE", candidateId, d);
                    return new SelDecisionResult(
                            r.decision() == null ? null : decision(r.decision()),
                            r.listing() == null ? null : listing(r.listing()),
                            r.submission() == null
                                    ? null
                                    : new SelSubmission(
                                            r.submission().status(),
                                            r.submission().inboxItemId() == null
                                                    ? null
                                                    : String.valueOf(
                                                            r.submission().inboxItemId()),
                                            r.submission().errors()));
                });
    }

    @Operation(
            operationId = "selectionListings",
            summary = "上架进度列表（最近的在前；可按状态 RUNNING / WAITING / FAILED / LISTED / ABORTED 过滤）")
    @GetMapping("/listings")
    @RequirePermission(Permissions.SELECTION_READ)
    List<SelListing> listings(
            @RequestParam(required = false) String status, @RequestParam(required = false) Integer limit) {
        return decisions.listings(status, limit == null ? 50 : limit).stream()
                .map(SelectionAdminController::listing)
                .toList();
    }

    @Operation(operationId = "selectionListingFlow", summary = "一键上架的流程进度（七步：状态、尝试次数、失败原因、等待原因）")
    @GetMapping("/listings/{decisionId}/flow")
    @RequirePermission(Permissions.SELECTION_READ)
    SelListing flow(@PathVariable String decisionId) {
        return decisions
                .listing(id(decisionId))
                .map(SelectionAdminController::listing)
                .orElseThrow(() -> new BizException(com.yuanyuan.selection.api.SelectionError.SEL_LISTING_NOT_FOUND));
    }

    @Operation(operationId = "selectionListingRetry", summary = "重试一键上架：从断点继续（可先改上架内容，只在发品提交被接受之前）")
    @PostMapping("/listings/{decisionId}/retry")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    SelListing retry(
            @PathVariable String decisionId,
            @RequestBody(required = false) SelRetryRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long did = id(decisionId);
        SelRetryRequest body = req == null ? new SelRetryRequest(null) : req;
        return idempotency.run(
                "admin:" + p.accountId(), "selection.listing.retry", idempotencyKey, body, SelListing.class, () -> {
                    ListingView v = decisions.retry(new RetryCommand(
                            did, body.content() == null ? null : content(body.content()), p.accountId()));
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("contentChanged", body.content() != null);
                    d.put("status", v.status());
                    d.put("currentStep", v.currentStep());
                    record(http, p, "SELECTION_LISTING_RETRY", "SELECTION_LISTING", decisionId, d);
                    return listing(v);
                });
    }

    // ------------------------------------------------------------------ 转换

    private static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static String str(Long v) {
        return v == null ? null : String.valueOf(v);
    }

    static SelRecommendation rec(RecommendationView r) {
        return new SelRecommendation(
                String.valueOf(r.candidateId()),
                r.rank(),
                r.bizDate(),
                String.valueOf(r.topicId()),
                r.topicName(),
                str(r.platformCategoryId()),
                r.title(),
                r.imageUrl(),
                String.valueOf(r.supplierId()),
                r.extProductId(),
                r.extVariantId(),
                r.sourceCost(),
                r.shippingCost(),
                r.landedCost(),
                r.floorPrice(),
                r.suggestedPrice(),
                r.marginAmount(),
                r.marginRate(),
                r.total(),
                r.confidence(),
                r.sourceCount(),
                r.scoreVersion(),
                r.dimensions(),
                r.reportStatus(),
                r.reportStatusKey(),
                r.outlook(),
                r.aiRecommendation(),
                r.notes());
    }

    private static SelCandidateDetail detail(CandidateDetailView d) {
        return new SelCandidateDetail(
                String.valueOf(d.candidateId()),
                String.valueOf(d.topicId()),
                d.topicName(),
                d.status(),
                d.lastBizDate(),
                d.filterHits(),
                d.notes(),
                d.costDetailJson(),
                d.latest().map(SelectionAdminController::rec).orElse(null),
                d.reportJson().orElse(null),
                d.verificationJson().orElse(null));
    }

    private static SelContent content(ListingContent c) {
        return new SelContent(
                c.title(),
                c.features(),
                c.description(),
                c.imageUrls(),
                str(c.categoryId()),
                c.brand(),
                c.attributes(),
                c.complianceConfirmed());
    }

    private static ListingContent content(SelContent c) {
        Long category = c.categoryId() == null || c.categoryId().isBlank() ? null : id(c.categoryId());
        return new ListingContent(
                c.title(),
                c.features(),
                c.description(),
                c.imageUrls(),
                category,
                c.brand(),
                c.attributes(),
                c.complianceConfirmed());
    }

    private static SelPreview preview(ListingPreview p) {
        return new SelPreview(
                content(p.content()),
                p.draftSource(),
                p.draftOutcome(),
                p.complianceFlags(),
                p.categoryPath(),
                p.sourceImages(),
                p.price(),
                p.stockCap(),
                p.maxStockCap(),
                p.deliveryMinDays(),
                p.deliveryMaxDays());
    }

    private static SelSibling sibling(SiblingView s) {
        return new SelSibling(
                String.valueOf(s.candidateId()),
                s.title(),
                s.imageUrl(),
                String.valueOf(s.supplierId()),
                s.extProductId(),
                s.status(),
                s.sourceCost(),
                s.shippingCost(),
                s.suggestedPrice(),
                s.marginRate(),
                s.total(),
                s.rank());
    }

    private static SelDecision decision(DecisionView d) {
        if (d == null) {
            return null;
        }
        return new SelDecision(
                String.valueOf(d.decisionId()),
                String.valueOf(d.candidateId()),
                d.decision(),
                d.reasonCode(),
                d.reasonCode() == null ? null : "SELECTION_REJECT_REASON." + d.reasonCode(),
                d.note(),
                d.aiRecommendation(),
                d.watchUntil(),
                String.valueOf(d.decidedBy()),
                d.decidedAt());
    }

    static SelListing listing(ListingView l) {
        if (l == null) {
            return null;
        }
        return new SelListing(
                String.valueOf(l.decisionId()),
                String.valueOf(l.candidateId()),
                l.title(),
                l.price(),
                l.stockCap(),
                l.status(),
                l.currentStep(),
                l.lastError(),
                l.nextRetryAt(),
                str(l.sourceProductId()),
                l.submissionNo(),
                str(l.productId()),
                str(l.offerId()),
                str(l.bindingId()),
                l.listedAt(),
                String.valueOf(l.createdBy()),
                l.createdAt(),
                l.steps());
    }

    private static SelWorkspace workspace(CandidateWorkspace w) {
        return new SelWorkspace(
                detail(w.detail()),
                w.evidence(),
                w.siblings().stream().map(SelectionAdminController::sibling).toList(),
                preview(w.preview()),
                decision(w.lastDecision()),
                listing(w.listing()),
                w.decidable(),
                w.listingEnabled(),
                w.gatewayEnabled(),
                w.pendingInboxItemId() == null ? null : String.valueOf(w.pendingInboxItemId()));
    }

    private void record(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String targetType,
            String target,
            Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", p.accountId(), 1L, action, targetType, target, detail, null, http.getRemoteAddr()));
    }
}
