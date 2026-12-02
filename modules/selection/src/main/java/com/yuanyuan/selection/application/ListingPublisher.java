package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.selection.api.SelectionDecisionApi;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.selection.infrastructure.DecisionRepository.DecisionRow;
import com.yuanyuan.selection.infrastructure.DecisionRepository.ListingRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.ScoreRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 「通过并上架」的检查与生效（平台 SPI 计划 X3 → AGW）：决策接口提交前调 {@link #check}，{@code listing.publish} 动作的 {@code validate} 调
 * {@link #check}、{@code execute} 调 {@link #publish}（在收件箱批准的事务里写决定、上架实例与步骤），七步流程在事务提交后另起（{@link #startFlow}，
 * 不在批准的事务里跑外部调用；失败由 {@code ListingFlowRetryJob} 续跑）。
 */
@Component
public class ListingPublisher {

    private static final Logger log = LoggerFactory.getLogger(ListingPublisher.class);

    /** 安全网：提交后流程没能启动时，重试任务在这之后接手。 */
    static final java.time.Duration START_GRACE = java.time.Duration.ofMinutes(2);

    /**
     * 动作输入（只放内部 id 与业务字段）。
     *
     * @param operatorId 点「通过并上架」的员工（记为决定人与发品提交人；批准人记在动作记录上）
     */
    public record Request(
            long candidateId, ListingContent content, BigDecimal price, Integer stockCap, long operatorId) {}

    private final PipelineRepository pipeline;
    private final DecisionRepository repo;
    private final SelectionSettings selection;
    private final PipelineSettings pipelineSettings;
    private final ListingSettings settings;
    private final ListingGuards guards;
    private final ListingDraftWriter drafts;
    private final ListingFlow flow;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final TransactionTemplate outside;
    private final JsonMapper json = JsonMapper.builder().build();

    ListingPublisher(
            PipelineRepository pipeline,
            DecisionRepository repo,
            SelectionSettings selection,
            PipelineSettings pipelineSettings,
            ListingSettings settings,
            ListingGuards guards,
            ListingDraftWriter drafts,
            ListingFlow flow,
            IdGenerator ids,
            TransactionTemplate tx,
            PlatformTransactionManager txManager) {
        this.pipeline = pipeline;
        this.repo = repo;
        this.selection = selection;
        this.pipelineSettings = pipelineSettings;
        this.settings = settings;
        this.guards = guards;
        this.drafts = drafts;
        this.flow = flow;
        this.ids = ids;
        this.tx = tx;
        this.outside = new TransactionTemplate(txManager);
        this.outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /** 全部护栏（开关、候选可决定、内容、毛利、类目、库存上限、每日上限）；不过抛 SEL_ 错误。 */
    public CandidateRow check(Request r) {
        if (!selection.enabled()) {
            throw new BizException(SelectionError.SEL_DISABLED);
        }
        if (!settings.enabled()) {
            throw new BizException(SelectionError.SEL_LISTING_DISABLED);
        }
        CandidateRow c = candidate(r.candidateId());
        if (blocked(c.id())) {
            throw new BizException(SelectionError.SEL_ALREADY_DECIDED);
        }
        TopicRow topic = pipeline.topic(c.topicId()).orElse(null);
        guards.list(
                c,
                r.content(),
                allowedImages(c, topic),
                r.price() == null ? null : Money.of(r.price(), SiteContext.currency()),
                r.stockCap(),
                today());
        return c;
    }

    /** 试运行用：售价下的毛利（候选须已有测算）。 */
    public LandedCost.Breakdown margin(CandidateRow c, BigDecimal price) {
        return guards.margin(c, Money.of(price, SiteContext.currency()));
    }

    /**
     * 写决定、上架实例与七步步骤（在调用方事务里；与 X3 的人工确认即执行同一段逻辑），再登记事务提交后启动流程。幂等：候选已有进行中的上架且是同一人同一售价
     * 提交的，返回那一次的决定。
     *
     * @return 决定 id
     */
    public long publish(Request r) {
        CandidateRow c = candidate(r.candidateId());
        LocalDate today = today();
        LocalDateTime now = now();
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
                SelectionDecisionApi.LIST,
                null,
                null,
                aiRec,
                overrides(c, r),
                expectation,
                null,
                r.operatorId(),
                now);
        Long existing = tx.execute(s -> {
            repo.lockCandidate(c.id());
            Optional<DecisionRow> last = repo.latestDecision(c.id());
            if (last.isPresent() && blocking(last.get())) {
                Optional<ListingRow> l = repo.listing(last.get().id());
                if (SelectionDecisionApi.LIST.equals(last.get().decision())
                        && last.get().decidedBy() == r.operatorId()
                        && l.isPresent()
                        && l.get().price().compareTo(r.price()) == 0) {
                    return last.get().id();
                }
                throw new BizException(SelectionError.SEL_ALREADY_DECIDED);
            }
            if (repo.listDecisionsOn(today) >= guards.perDay()) {
                throw new BizException(SelectionError.SEL_LISTING_DAILY_LIMIT);
            }
            repo.insertDecision(row);
            repo.insertListing(
                    ids.nextId(),
                    decisionId,
                    c.id(),
                    c.supplierId(),
                    c.extProductId(),
                    c.extVariantId(),
                    json.writeValueAsString(r.content()),
                    r.price(),
                    r.stockCap(),
                    SelectionDecisionApi.STEPS.getFirst(),
                    r.operatorId(),
                    now);
            repo.insertSteps(decisionId, SelectionDecisionApi.STEPS, now);
            repo.scheduleStart(decisionId, now.plus(START_GRACE), now);
            return null;
        });
        if (existing != null) {
            return existing;
        }
        startFlow(decisionId);
        return decisionId;
    }

    /**
     * 启动七步流程：有活动事务时登记到提交之后、挂起事务再跑（每步各自落盘，外部调用不在批准的事务里）；没有事务时直接跑。启动失败只记日志，
     * 由重试任务按 {@link #START_GRACE} 接手。
     */
    void startFlow(long decisionId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            run(decisionId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                outside.executeWithoutResult(s -> run(decisionId));
            }
        });
    }

    private void run(long decisionId) {
        try {
            flow.resume(decisionId, false);
        } catch (RuntimeException e) {
            log.warn(
                    "listing flow start failed decision={} error={}, retry job takes over",
                    decisionId,
                    e.getClass().getSimpleName());
        }
    }

    /** 候选最近一次决定是否还在生效（上架中或已上架、观察期内、驳回后的抑制期内）。 */
    public boolean blocked(long candidateId) {
        return repo.latestDecision(candidateId).map(this::blocking).orElse(false);
    }

    boolean blocking(DecisionRow d) {
        LocalDate today = today();
        return switch (d.decision()) {
            case SelectionDecisionApi.LIST ->
                repo.listing(d.id()).map(l -> !"ABORTED".equals(l.status())).orElse(true);
            case SelectionDecisionApi.WATCH ->
                d.watchUntil() != null && d.watchUntil().isAfter(today);
            case SelectionDecisionApi.REJECT -> !d.bizDate().isBefore(today.minusDays(pipelineSettings.suppressDays()));
            default -> false;
        };
    }

    /** 人改过的内容（与草稿或缺省值不同的字段）、售价（与建议价不同时）、库存上限。 */
    private String overrides(CandidateRow c, Request r) {
        TopicRow topic = pipeline.topic(c.topicId()).orElse(null);
        ListingContent draft = drafts.current(c, topic).content();
        ListingContent mine = r.content();
        ObjectNode o = json.createObjectNode();
        if (!Objects.equals(draft.title(), mine.title())) {
            o.put("title", mine.title());
        }
        if (!draft.features().equals(mine.features())) {
            mine.features().forEach(o.putArray("features")::add);
        }
        if (!Objects.equals(draft.description(), mine.description())) {
            o.put("description", mine.description());
        }
        if (!draft.imageUrls().equals(mine.imageUrls())) {
            mine.imageUrls().forEach(o.putArray("imageUrls")::add);
        }
        if (!Objects.equals(draft.categoryId(), mine.categoryId())) {
            o.put("categoryId", String.valueOf(mine.categoryId()));
        }
        if (!draft.attributes().equals(mine.attributes())) {
            ObjectNode a = o.putObject("attributes");
            mine.attributes().forEach(a::put);
        }
        if (c.suggestedPrice() == null || c.suggestedPrice().compareTo(r.price()) != 0) {
            o.put("price", r.price().toPlainString());
        }
        o.put("stockCap", r.stockCap());
        return json.writeValueAsString(o);
    }

    /** 可用的图片：草稿里的货源图片 + 候选主图。 */
    Set<String> allowedImages(CandidateRow c, TopicRow topic) {
        Set<String> out = new LinkedHashSet<>(drafts.current(c, topic).sourceImages());
        if (c.imageUrl() != null && !c.imageUrl().isBlank()) {
            out.add(c.imageUrl());
        }
        return out;
    }

    public CandidateRow candidate(long id) {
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

    private LocalDate today() {
        return selection.today();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(selection.clock().instant(), ZoneOffset.UTC);
    }
}
