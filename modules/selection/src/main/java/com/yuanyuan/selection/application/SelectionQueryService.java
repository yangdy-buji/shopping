package com.yuanyuan.selection.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.selection.api.SelectionQueryApi;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.RunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.ScoreRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link SelectionQueryApi} 的实现（只读）。 */
@Service
class SelectionQueryService implements SelectionQueryApi {

    private final PipelineRepository repo;
    private final PipelineSettings settings;
    private final SelectionSettings selection;
    private final DecisionRepository decisions;
    private final JsonMapper json = JsonMapper.builder().build();

    SelectionQueryService(
            PipelineRepository repo,
            PipelineSettings settings,
            SelectionSettings selection,
            DecisionRepository decisions) {
        this.repo = repo;
        this.settings = settings;
        this.selection = selection;
        this.decisions = decisions;
    }

    @Override
    public List<RecommendationView> today() {
        return list(selection.today());
    }

    @Override
    public List<RecommendationView> list(LocalDate bizDate) {
        int limit = settings.dailyLimit();
        // X3：上架中或已上架、观察期内、驳回后抑制期内的候选不再出现（决定以 sel_decision 为准，流水线每天会重写候选状态）
        LocalDate today = selection.today();
        Set<Long> decided = new HashSet<>(decisions.blockedCandidates(today, today.minusDays(settings.suppressDays())));
        List<RecommendationView> out = new ArrayList<>();
        for (ScoreRow s : repo.scoresOf(bizDate)) {
            if (s.rankNo() > limit) {
                break;
            }
            if (decided.contains(s.candidateId())) {
                continue;
            }
            repo.candidate(s.candidateId())
                    .filter(c -> "PASSED".equals(c.status()))
                    .ifPresent(c -> out.add(view(c, s)));
        }
        return out;
    }

    @Override
    public Optional<CandidateDetailView> detail(long candidateId) {
        return repo.candidate(candidateId).map(c -> {
            JsonNode fr = parse(c.filterResultJson());
            List<FilterHitView> hits = new ArrayList<>();
            fr.path("hits")
                    .forEach(h -> hits.add(new FilterHitView(
                            h.path("code").asString(""),
                            "SELECTION_FILTER." + h.path("code").asString(""),
                            h.path("detail").asString(""))));
            List<String> notes = new ArrayList<>();
            fr.path("notes").forEach(n -> notes.add(n.asString("")));
            Optional<ScoreRow> score = repo.latestScore(c.id());
            Optional<AiRunRow> report = score.map(ScoreRow::aiRunId).flatMap(repo::aiRun);
            return new CandidateDetailView(
                    c.id(),
                    c.topicId(),
                    repo.topic(c.topicId()).map(TopicRow::displayName).orElse(""),
                    c.status(),
                    c.lastBizDate(),
                    hits,
                    notes,
                    c.costDetailJson(),
                    score.map(s -> view(c, s)),
                    report.map(AiRunRow::outputJson),
                    report.map(AiRunRow::verificationJson));
        });
    }

    @Override
    public Optional<PipelineRunView> run(LocalDate bizDate) {
        return repo.run(bizDate).map(SelectionQueryService::runView);
    }

    private RecommendationView view(CandidateRow c, ScoreRow s) {
        Optional<TopicRow> topic = repo.topic(c.topicId());
        List<DimensionView> dims = new ArrayList<>();
        for (JsonNode d : parse(s.dimensionsJson())) {
            List<String> args = new ArrayList<>();
            d.path("basisArgs").forEach(a -> args.add(a.asString("")));
            dims.add(new DimensionView(
                    d.path("code").asString(""),
                    d.path("score").decimalValue(),
                    d.path("weight").decimalValue(),
                    d.path("basisKey").asString(""),
                    args));
        }
        Optional<JsonNode> report = Optional.ofNullable(s.aiRunId())
                .flatMap(repo::aiRun)
                .map(AiRunRow::outputJson)
                .map(this::parse);
        List<String> notes = new ArrayList<>();
        parse(c.filterResultJson()).path("notes").forEach(n -> notes.add(n.asString("")));
        return new RecommendationView(
                c.id(),
                s.rankNo(),
                s.bizDate(),
                c.topicId(),
                topic.map(TopicRow::displayName).orElse(""),
                topic.map(TopicRow::platformCategoryId).orElse(null),
                c.title(),
                c.imageUrl(),
                c.supplierId(),
                c.extProductId(),
                c.extVariantId(),
                money(c.sourceCost()),
                money(c.shippingCost()),
                money(c.landedCost()),
                money(c.floorPrice()),
                money(c.suggestedPrice()),
                money(c.marginAmount()),
                c.marginRate(),
                s.total(),
                s.confidence(),
                s.sourceCount(),
                s.scoreVersion(),
                dims,
                s.reportStatus(),
                "SELECTION_REPORT_STATUS." + s.reportStatus(),
                report.map(r -> r.path("outlook").asString(null)).orElse(null),
                report.map(r -> r.path("recommendation").path("action").asString(null))
                        .orElse(null),
                notes);
    }

    private static PipelineRunView runView(RunRow r) {
        return new PipelineRunView(
                r.bizDate(),
                r.step(),
                r.status(),
                r.clusterMode(),
                r.scoreVersion(),
                r.signalCount(),
                r.topicCount(),
                r.candidateCount(),
                r.filteredCount(),
                r.recommendedCount(),
                r.reportCount(),
                r.attempts(),
                r.lastError(),
                instant(r.startedAt()),
                instant(r.finishedAt()));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static Money money(BigDecimal b) {
        return b == null ? null : Money.of(b, SiteContext.currency());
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
}
