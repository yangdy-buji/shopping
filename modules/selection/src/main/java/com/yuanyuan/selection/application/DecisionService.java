package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.selection.api.SelectionDecisionApi;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.SelectionQueryApi;
import com.yuanyuan.selection.api.SelectionQueryApi.CandidateDetailView;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.selection.infrastructure.DecisionRepository.DecisionRow;
import com.yuanyuan.selection.infrastructure.DecisionRepository.ListingRow;
import com.yuanyuan.selection.infrastructure.DecisionRepository.StepRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.ScoreRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link SelectionDecisionApi} 的实现（平台 SPI 计划 X3）：决策、工作台、草稿、改价试算与上架流程的入口。 */
@Service
class DecisionService implements SelectionDecisionApi {

    static final int EVIDENCE_DAYS = 7;
    static final int MAX_EVIDENCE = 30;

    private final PipelineRepository pipeline;
    private final DecisionRepository repo;
    private final SelectionQueryApi query;
    private final SelectionSettings selection;
    private final PipelineSettings pipelineSettings;
    private final ListingSettings settings;
    private final ListingGuards guards;
    private final ListingDraftWriter drafts;
    private final ListingFlow flow;
    private final ListingPublisher publisher;
    private final GatewayLink gateway;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    DecisionService(
            PipelineRepository pipeline,
            DecisionRepository repo,
            SelectionQueryApi query,
            SelectionSettings selection,
            PipelineSettings pipelineSettings,
            ListingSettings settings,
            ListingGuards guards,
            ListingDraftWriter drafts,
            ListingFlow flow,
            ListingPublisher publisher,
            GatewayLink gateway,
            IdGenerator ids,
            TransactionTemplate tx) {
        this.pipeline = pipeline;
        this.repo = repo;
        this.query = query;
        this.selection = selection;
        this.pipelineSettings = pipelineSettings;
        this.settings = settings;
        this.guards = guards;
        this.drafts = drafts;
        this.flow = flow;
        this.publisher = publisher;
        this.gateway = gateway;
        this.ids = ids;
        this.tx = tx;
    }

    @Override
    public LocalDate today() {
        return selection.today();
    }

    @Override
    public boolean listingEnabled() {
        return selection.enabled() && settings.enabled();
    }

    // ------------------------------------------------------------------ 工作台

    @Override
    public Optional<CandidateWorkspace> workspace(long candidateId) {
        Optional<CandidateDetailView> detail = query.detail(candidateId);
        if (detail.isEmpty()) {
            return Optional.empty();
        }
        CandidateRow c = pipeline.candidate(candidateId).orElseThrow();
        Optional<TopicRow> topic = pipeline.topic(c.topicId());
        Optional<DecisionRow> last = repo.latestDecision(candidateId);
        Optional<ListingRow> listing =
                last.filter(d -> LIST.equals(d.decision())).flatMap(d -> repo.listing(d.id()));
        Long pending = gateway.pending(ListingGuards.ACTION, DecisionTargets.candidate(candidateId))
                .map(InboxApi.InboxItemView::id)
                .orElse(null);
        return Optional.of(new CandidateWorkspace(
                detail.get(),
                evidence(c),
                siblings(c),
                preview(c, topic.orElse(null), listing),
                last.map(DecisionService::view).orElse(null),
                listing.map(this::view).orElse(null),
                pending == null && decidable(c, last),
                listingEnabled(),
                gateway.enabled(),
                pending));
    }

    private boolean decidable(CandidateRow c, Optional<DecisionRow> last) {
        if (!"PASSED".equals(c.status())) {
            return false;
        }
        return last.map(d -> !publisher.blocking(d)).orElse(true);
    }

    private List<EvidenceView> evidence(CandidateRow c) {
        LocalDate to = c.lastBizDate();
        List<EvidenceView> out = new ArrayList<>();
        for (SignalRow s : pipeline.topicSignals(c.topicId(), to.minusDays(EVIDENCE_DAYS - 1L), to)) {
            List<String> urls = new ArrayList<>();
            for (JsonNode e : parse(s.evidenceJson())) {
                String u = e.path("url").asString("");
                if (u.startsWith("https://")) {
                    urls.add(u);
                }
            }
            out.add(new EvidenceView(s.sourceCode(), s.bizDate(), s.text(), s.metricType(), s.strength(), urls));
        }
        // 最近的在前，最多 30 条
        java.util.Collections.reverse(out);
        return out.size() > MAX_EVIDENCE ? List.copyOf(out.subList(0, MAX_EVIDENCE)) : out;
    }

    private List<SiblingView> siblings(CandidateRow c) {
        List<SiblingView> out = new ArrayList<>();
        for (CandidateRow s : pipeline.candidatesOf(c.lastBizDate())) {
            if (s.topicId() != c.topicId() || out.size() >= 3) {
                continue;
            }
            Optional<ScoreRow> score = pipeline.latestScore(s.id());
            out.add(new SiblingView(
                    s.id(),
                    s.title(),
                    s.imageUrl(),
                    s.supplierId(),
                    s.extProductId(),
                    s.status(),
                    money(s.sourceCost()),
                    money(s.shippingCost()),
                    money(s.suggestedPrice()),
                    s.marginRate(),
                    score.map(ScoreRow::total).orElse(null),
                    score.map(ScoreRow::rankNo).orElse(null)));
        }
        return out;
    }

    private ListingPreview preview(CandidateRow c, TopicRow topic, Optional<ListingRow> listing) {
        ListingDraftWriter.Draft draft = drafts.current(c, topic);
        Optional<ListingRow> live = listing.filter(l -> !"ABORTED".equals(l.status()));
        ListingContent content = live.map(flow::content).orElse(draft.content());
        Optional<ListingGuards.CategoryCheck> cat = safeCategory(content.categoryId());
        JsonNode cost = parse(c.costDetailJson());
        Integer maxDays = cost.hasNonNull("shippingMaxDays")
                ? cost.path("shippingMaxDays").asInt()
                : null;
        Money price = live.map(l -> Money.of(l.price(), SiteContext.currency())).orElse(money(c.suggestedPrice()));
        int stockCap = live.map(ListingRow::stockCap).orElse(guards.maxStockCap());
        return new ListingPreview(
                content,
                draft.source(),
                draft.outcome(),
                cat.map(x -> List.copyOf(x.complianceFlags())).orElse(List.of()),
                cat.map(x -> x.info().path()).orElse(null),
                draft.sourceImages(),
                price,
                stockCap,
                guards.maxStockCap(),
                null,
                maxDays);
    }

    private Optional<ListingGuards.CategoryCheck> safeCategory(Long categoryId) {
        try {
            return guards.category(categoryId);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ 草稿与改价

    @Override
    public ListingPreview generateDraft(long candidateId, long operatorId) {
        if (!selection.enabled()) {
            throw new BizException(SelectionError.SEL_DISABLED);
        }
        CandidateRow c = candidate(candidateId);
        TopicRow topic = pipeline.topic(c.topicId()).orElse(null);
        String path = topic == null
                ? null
                : safeCategory(topic.platformCategoryId())
                        .map(x -> x.info().path())
                        .orElse(null);
        drafts.generate(c, topic, path, selection.today(), now());
        Optional<ListingRow> listing = repo.latestDecision(candidateId)
                .filter(d -> LIST.equals(d.decision()))
                .flatMap(d -> repo.listing(d.id()));
        return preview(c, topic, listing);
    }

    @Override
    public PriceCheck priceCheck(long candidateId, Money price) {
        CandidateRow c = candidate(candidateId);
        LandedCost.Breakdown b = guards.margin(c, price);
        var floor = pipelineSettings.costParams().marginFloor();
        return new PriceCheck(
                b.price(),
                b.sourceCost(),
                b.shipping(),
                b.paymentFee(),
                b.returnReserve(),
                b.cac(),
                b.landedCost(),
                b.marginAmount(),
                b.marginRate(),
                floor,
                b.marginRate().compareTo(floor) >= 0);
    }

    // ------------------------------------------------------------------ 决策

    @Override
    public DecisionResult decide(DecideCommand cmd) {
        if (!selection.enabled()) {
            throw new BizException(SelectionError.SEL_DISABLED);
        }
        String decision = cmd.decision() == null ? "" : cmd.decision().strip().toUpperCase();
        if (!Set.of(LIST, WATCH, REJECT).contains(decision)) {
            throw new BizException(SelectionError.SEL_DECISION_INVALID);
        }
        CandidateRow c = candidate(cmd.candidateId());
        if (LIST.equals(decision)) {
            return list(cmd);
        }
        LocalDate today = selection.today();
        LocalDateTime now = now();
        if (REJECT.equals(decision)
                && (cmd.reasonCode() == null
                        || !REJECT_REASONS.contains(cmd.reasonCode())
                        || ("OTHER".equals(cmd.reasonCode()) && blank(cmd.note())))) {
            throw new BizException(SelectionError.SEL_REJECT_REASON_REQUIRED);
        }
        Optional<AiRunRow> report = pipeline.latestScore(c.id())
                .map(ScoreRow::aiRunId)
                .flatMap(id -> id == null ? Optional.empty() : pipeline.aiRun(id));
        JsonNode reportJson = report.map(AiRunRow::outputJson).map(this::parse).orElse(json.createObjectNode());
        String aiRec = reportJson.path("recommendation").path("action").asString(null);
        String expectation =
                reportJson.hasNonNull("expectation") ? json.writeValueAsString(reportJson.path("expectation")) : null;
        long decisionId = ids.nextId();
        DecisionRow row = new DecisionRow(
                decisionId,
                c.id(),
                c.topicId(),
                today,
                decision,
                REJECT.equals(decision) ? cmd.reasonCode() : null,
                blank(cmd.note()) ? null : cmd.note().strip(),
                aiRec,
                null,
                expectation,
                WATCH.equals(decision) ? today.plusDays(settings.watchDays()) : null,
                cmd.operatorId(),
                now);
        tx.executeWithoutResult(s -> {
            repo.lockCandidate(c.id());
            if (publisher.blocked(c.id())) {
                throw new BizException(SelectionError.SEL_ALREADY_DECIDED);
            }
            repo.insertDecision(row);
            if (REJECT.equals(decision)) {
                pipeline.suppressTopic(c.topicId(), today.plusDays(pipelineSettings.suppressDays()), now);
            }
        });
        return new DecisionResult(view(row), null);
    }

    /**
     * 「通过并上架」（AGW）：先在这里跑一遍护栏（不过直接报错，不进收件箱），再经动作网关提交 {@code listing.publish}（来源 {@code USER:<员工 id>}）。
     * L1 进「待我处理」，批准后由动作写决定并启动流程；策略为 L2 以上且在限额内时直接生效。网关关闭时 AGT_GATEWAY_DISABLED（按钮置灰），不绕过网关。
     */
    private DecisionResult list(DecideCommand cmd) {
        ListingPublisher.Request req = new ListingPublisher.Request(
                cmd.candidateId(),
                cmd.content(),
                cmd.price() == null ? null : cmd.price().amount(),
                cmd.stockCap(),
                cmd.operatorId());
        publisher.check(req);
        if (gateway.pending(ListingGuards.ACTION, DecisionTargets.candidate(cmd.candidateId()))
                .isPresent()) {
            throw new BizException(SelectionError.SEL_ALREADY_DECIDED);
        }
        ActionSubmitResult r = gateway.submit(
                ListingGuards.ACTION, DecisionTargets.candidate(cmd.candidateId()), req, cmd.operatorId());
        if ("REJECTED".equals(r.status())) {
            throw rejected(r.errors());
        }
        GatewaySubmission submission = new GatewaySubmission(r.status(), r.inboxItemId(), r.errors());
        if (!"EXECUTED".equals(r.status())) {
            return new DecisionResult(null, null, submission);
        }
        Optional<DecisionRow> d = repo.latestDecision(cmd.candidateId());
        return new DecisionResult(
                d.map(DecisionService::view).orElse(null),
                d.flatMap(x -> repo.listing(x.id())).map(this::view).orElse(null),
                submission);
    }

    /** 网关的校验原因码就是护栏的 SEL_ 错误码（动作 validate 由护栏异常转来）。 */
    private static BizException rejected(List<String> errors) {
        String first = errors == null || errors.isEmpty() ? "" : errors.getFirst();
        for (SelectionError e : SelectionError.values()) {
            if (e.code().equals(first)) {
                return new BizException(e);
            }
        }
        return new BizException(SelectionError.SEL_DECISION_INVALID).withDetails(java.util.Map.of("errors", errors));
    }

    // ------------------------------------------------------------------ 上架进度

    @Override
    public List<ListingView> listings(String status, int limit) {
        return repo.listings(status, Math.clamp(limit, 1, 200)).stream()
                .map(this::view)
                .toList();
    }

    @Override
    public Optional<ListingView> listing(long decisionId) {
        return repo.listing(decisionId).map(this::view);
    }

    @Override
    public ListingView retry(RetryCommand cmd) {
        ListingRow l = repo.listing(cmd.decisionId())
                .orElseThrow(() -> new BizException(SelectionError.SEL_LISTING_NOT_FOUND));
        if ("LISTED".equals(l.status()) || "ABORTED".equals(l.status())) {
            throw new BizException(SelectionError.SEL_LISTING_NOT_RETRYABLE);
        }
        if (cmd.content() != null) {
            List<StepRow> steps = repo.steps(l.decisionId());
            boolean submitted = steps.stream()
                    .anyMatch(s -> "LISTING_SUBMIT".equals(s.step()) && ListingFlow.SUCCEEDED.equals(s.status()));
            if (submitted) {
                throw new BizException(SelectionError.SEL_LISTING_NOT_RETRYABLE);
            }
            CandidateRow c = candidate(l.candidateId());
            guards.content(
                    cmd.content(),
                    publisher.allowedImages(c, pipeline.topic(c.topicId()).orElse(null)));
            ListingContent before = flow.content(l);
            LocalDateTime now = now();
            repo.updateContent(l.decisionId(), json.writeValueAsString(cmd.content()), now);
            if (!before.imageUrls().equals(cmd.content().imageUrls())) {
                // 换了图：素材登记重做（入库不受影响）
                repo.saveStep(l.decisionId(), "ASSET_REGISTER", ListingFlow.PENDING, false, null, null, null, now);
            }
        }
        flow.resume(l.decisionId(), true);
        return repo.listing(l.decisionId()).map(this::view).orElseThrow();
    }

    // ------------------------------------------------------------------ 视图

    private static DecisionView view(DecisionRow d) {
        return new DecisionView(
                d.id(),
                d.candidateId(),
                d.decision(),
                d.reasonCode(),
                d.note(),
                d.aiRecommendation(),
                d.watchUntil(),
                d.decidedBy(),
                instant(d.decidedAt()));
    }

    private ListingView view(ListingRow l) {
        List<FlowStepView> steps = new ArrayList<>();
        for (StepRow s : repo.steps(l.decisionId())) {
            JsonNode out = parse(s.outputJson());
            steps.add(new FlowStepView(
                    s.step(),
                    s.seq(),
                    s.status(),
                    s.attempt(),
                    s.errorKind(),
                    s.lastError(),
                    ListingFlow.WAITING.equals(s.status())
                            ? out.path("waitingFor").asString(null)
                            : null,
                    instant(s.updatedAt())));
        }
        String title = "";
        try {
            title = flow.content(l).title();
        } catch (RuntimeException ignored) {
            // 内容读不出时标题留空，进度照常展示
        }
        return new ListingView(
                l.decisionId(),
                l.candidateId(),
                title,
                Money.of(l.price(), SiteContext.currency()),
                l.stockCap(),
                l.status(),
                l.currentStep(),
                l.lastError(),
                instant(l.nextRetryAt()),
                l.sourceProductId(),
                l.submissionNo(),
                l.productId(),
                l.offerId(),
                l.bindingId(),
                instant(l.listedAt()),
                l.createdBy(),
                instant(l.createdAt()),
                steps);
    }

    // ------------------------------------------------------------------ 工具

    private CandidateRow candidate(long id) {
        return pipeline.candidate(id).orElseThrow(() -> new BizException(SelectionError.SEL_CANDIDATE_NOT_FOUND));
    }

    private JsonNode parse(String s) {
        if (s == null || s.isBlank()) {
            return json.createObjectNode();
        }
        try {
            return json.readTree(s);
        } catch (RuntimeException e) {
            return json.createObjectNode();
        }
    }

    private static Money money(java.math.BigDecimal b) {
        return b == null ? null : Money.of(b, SiteContext.currency());
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(selection.clock().instant(), ZoneOffset.UTC);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
