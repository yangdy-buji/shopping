package com.yuanyuan.selection.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.selection.application.sources.InternalTrendSource;
import com.yuanyuan.selection.domain.SignalNormalizer;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.RawValue;
import com.yuanyuan.selection.infrastructure.PipelineRepository.RunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 选品流水线编排（平台 SPI 计划 X2 步骤 1；设计变更 platform-spi #616、#618）：每个业务日一行 {@code sel_pipeline_run}，步骤
 * NORMALIZE → CLUSTER → MATCH → SCORE → REPORT → DONE，每步完成写断点，重跑从未完成的步骤继续（DONE 的当天不再跑；要重算先
 * {@link #rerun(LocalDate)}）。聚类缺省走批量：提交后状态 WAITING_BATCH 并返回，{@code AiBatchCompleted(purpose = selection.cluster)}
 * 到达（{@link BatchResultListener}）或下一次任务轮询时继续；超过 {@code selection.cluster.batch-timeout-hours} 未完成改为同步逐条兜底。
 *
 * <p>外部调用（AI、supply）都不在事务里；每步的写库各自短事务。开关：{@code selection.enabled} 与 {@code selection.pipeline} 都开才跑。
 */
@Service
public class PipelineRunner {

    private static final Logger log = LoggerFactory.getLogger(PipelineRunner.class);

    public static final String NORMALIZE = "NORMALIZE";
    public static final String CLUSTER = "CLUSTER";
    public static final String MATCH = "MATCH";
    public static final String SCORE = "SCORE";
    public static final String REPORT = "REPORT";
    public static final String DONE = "DONE";

    /** 一次调用的结果：状态（SUCCEEDED / WAITING_BATCH / FAILED / SKIPPED / DISABLED）与当天的运行行。 */
    public record Outcome(String status, Optional<RunRow> run) {}

    private final PipelineRepository repo;
    private final PipelineSettings settings;
    private final SelectionSettings selection;
    private final TopicClusterer clusterer;
    private final SourceMatcher matcher;
    private final CandidateScorer scorer;
    private final AnalysisReporter reporter;
    private final CatalogAdminApi catalog;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    PipelineRunner(
            PipelineRepository repo,
            PipelineSettings settings,
            SelectionSettings selection,
            TopicClusterer clusterer,
            SourceMatcher matcher,
            CandidateScorer scorer,
            AnalysisReporter reporter,
            CatalogAdminApi catalog,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.selection = selection;
        this.clusterer = clusterer;
        this.matcher = matcher;
        this.scorer = scorer;
        this.reporter = reporter;
        this.catalog = catalog;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    /** 今天（业务日）。 */
    public LocalDate today() {
        return selection.today();
    }

    /** 跑（或继续）某个业务日。 */
    public synchronized Outcome run(LocalDate bizDate) {
        if (!settings.enabled()) {
            return new Outcome("DISABLED", repo.run(bizDate));
        }
        boolean inserted = repo.insertRun(ids.nextId(), bizDate, now());
        RunRow row = repo.run(bizDate).orElseThrow();
        if (DONE.equals(row.step())) {
            return new Outcome(row.status(), Optional.of(row));
        }
        LocalDateTime staleBefore = now().minusMinutes(settings.staleRunMinutes());
        if (!repo.claim(row.id(), row.version(), "FAILED".equals(row.status()), inserted, staleBefore, now())) {
            return new Outcome("BUSY", repo.run(bizDate));
        }
        String step = row.step();
        try {
            if (NORMALIZE.equals(step)) {
                normalize(row, bizDate);
                step = CLUSTER;
            }
            if (CLUSTER.equals(step)) {
                if (!cluster(repo.run(bizDate).orElseThrow(), bizDate)) {
                    return new Outcome("WAITING_BATCH", repo.run(bizDate));
                }
                step = MATCH;
            }
            if (MATCH.equals(step)) {
                match(row, bizDate);
                step = SCORE;
            }
            CategoryIndex categories = categories();
            if (SCORE.equals(step)) {
                CandidateScorer.Counts c = scorer.scoreDay(bizDate, categories, settings, now());
                Map<String, Object> counts = new LinkedHashMap<>();
                counts.put("filtered_count", c.filtered());
                counts.put("recommended_count", Math.min(c.scored(), settings.dailyLimit()));
                counts.put("score_version", settings.weights().version());
                repo.checkpoint(row.id(), REPORT, "RUNNING", counts, now());
                step = REPORT;
            }
            if (REPORT.equals(step)) {
                AnalysisReporter.Counts c = reporter.report(bizDate, categories, settings, now());
                repo.purgeLinks(bizDate.minusDays(settings.retentionDays()));
                repo.checkpoint(row.id(), DONE, "SUCCEEDED", Map.of("report_count", c.generated() + c.reused()), now());
            }
            RunRow done = repo.run(bizDate).orElseThrow();
            log.info(
                    "selection pipeline {}: signals={}, topics={}, candidates={}, filtered={}, recommended={}, reports={}",
                    bizDate,
                    done.signalCount(),
                    done.topicCount(),
                    done.candidateCount(),
                    done.filteredCount(),
                    done.recommendedCount(),
                    done.reportCount());
            return new Outcome(done.status(), Optional.of(done));
        } catch (RuntimeException e) {
            String detail = step + ": " + e.getClass().getSimpleName();
            repo.fail(row.id(), step, detail.length() > 255 ? detail.substring(0, 255) : detail, now());
            log.error("selection pipeline {} failed at {}", bizDate, step, e);
            return new Outcome("FAILED", repo.run(bizDate));
        }
    }

    /** 手动重算：删掉当天的运行与分数（主题、候选、AI 产出保留，同一输入复用），再从头跑。 */
    public Outcome rerun(LocalDate bizDate) {
        tx.executeWithoutResult(st -> repo.clearDay(bizDate));
        return run(bizDate);
    }

    /** 批次完成（事件或轮询）：继续等它的那一天。 */
    public Optional<Outcome> resumeBatch(long batchId) {
        return repo.runByBatch(batchId)
                .filter(r -> "WAITING_BATCH".equals(r.status()))
                .map(r -> run(r.bizDate()));
    }

    /** 任务轮询：继续所有在等批次的运行（结果已出或已超时）。 */
    public void resumeWaiting() {
        for (RunRow r : repo.runsWaitingForBatch()) {
            run(r.bizDate());
        }
    }

    // ---------------------------------------------------------------- 步骤

    private void normalize(RunRow row, LocalDate bizDate) {
        List<SignalRow> signals = repo.signalsOf(bizDate, InternalTrendSource.SELF_REPORTED);
        Map<String, List<BigDecimal>> history = new HashMap<>();
        for (RawValue v : repo.rawValues(bizDate.minusDays(29), bizDate)) {
            history.computeIfAbsent(SignalNormalizer.key(v.sourceCode(), v.metricType()), k -> new ArrayList<>())
                    .add(v.rawValue());
        }
        Map<Long, BigDecimal> strengths = SignalNormalizer.normalize(
                signals.stream()
                        .map(s ->
                                new SignalNormalizer.Observation(s.id(), s.sourceCode(), s.metricType(), s.rawValue()))
                        .toList(),
                history);
        tx.executeWithoutResult(st -> {
            repo.updateStrengths(strengths);
            repo.checkpoint(row.id(), CLUSTER, "RUNNING", Map.of("signal_count", signals.size()), now());
        });
    }

    /** @return false 表示在等批次 */
    private boolean cluster(RunRow row, LocalDate bizDate) {
        List<SignalRow> signals = repo.signalsOf(bizDate, InternalTrendSource.SELF_REPORTED);
        if (signals.isEmpty()) {
            repo.checkpoint(row.id(), MATCH, "RUNNING", Map.of("topic_count", 0, "cluster_mode", "SYNC"), now());
            return true;
        }
        CategoryIndex categories = categories();
        List<TopicClusterer.Chunk> chunks = clusterer.chunks(bizDate, signals, categories, settings.chunkSize());
        TopicClusterer.Result result;
        if (row.batchId() != null) {
            Optional<Map<String, com.yuanyuan.agent.api.AiBatchItemResult>> results =
                    clusterer.batchResults(row.batchId());
            boolean timedOut = row.batchSubmittedAt() != null
                    && row.batchSubmittedAt()
                            .plus(Duration.ofHours(settings.batchTimeoutHours()))
                            .isBefore(now());
            if (results.isEmpty() && !timedOut) {
                repo.checkpoint(row.id(), CLUSTER, "WAITING_BATCH", Map.of(), now());
                return false;
            }
            result = clusterer.cluster(bizDate, chunks, results, true, categories, now());
            if (results.isEmpty()) {
                log.warn("selection cluster batch {} timed out; clustered synchronously", row.batchId());
            }
        } else if ("BATCH".equals(settings.clusterMode())) {
            Optional<Long> batchId = clusterer.submitBatch(chunks);
            if (batchId.isPresent()) {
                repo.markWaitingBatch(row.id(), batchId.get(), now());
                return false;
            }
            result = clusterer.cluster(bizDate, chunks, Optional.empty(), true, categories, now());
        } else {
            result = clusterer.cluster(bizDate, chunks, Optional.empty(), true, categories, now());
        }
        int topics = clusterer.apply(bizDate, result.clusters(), now());
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("topic_count", topics);
        counts.put("cluster_mode", result.mode());
        repo.checkpoint(row.id(), MATCH, "RUNNING", counts, now());
        return true;
    }

    private void match(RunRow row, LocalDate bizDate) {
        repo.reactivateExpiredSuppressions(bizDate, now());
        record Ranked(TopicRow topic, BigDecimal demand) {}
        List<Ranked> ranked = new ArrayList<>();
        for (TopicRow t : repo.topicsOf(bizDate)) {
            if ("SUPPRESSED".equals(t.status()) || "EXPIRED".equals(t.status())) {
                repo.setSourcing(t.id(), "SUPPRESSED", bizDate, now());
                repo.dropTopicCandidates(t.id(), bizDate, now());
                continue;
            }
            BigDecimal demand = repo.topicSignals(t.id(), bizDate, bizDate).stream()
                    .map(s -> s.strength() == null ? new BigDecimal("0.5") : s.strength())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            ranked.add(new Ranked(t, demand));
        }
        ranked.sort(Comparator.comparing(Ranked::demand)
                .reversed()
                .thenComparing(r -> r.topic().name()));
        List<Long> suppliers = matcher.supplierIds(settings.supplierIds());
        int candidates = 0;
        for (int i = 0; i < ranked.size(); i++) {
            TopicRow t = ranked.get(i).topic();
            if (i >= settings.topicsPerDay()) {
                repo.setSourcing(t.id(), "SKIPPED", bizDate, now());
                repo.dropTopicCandidates(t.id(), bizDate, now());
                continue;
            }
            candidates += matcher.match(t, suppliers, settings.searchSize(), settings.keepPerTopic(), bizDate, now())
                    .size();
        }
        repo.checkpoint(row.id(), SCORE, "RUNNING", Map.of("candidate_count", candidates), now());
    }

    private CategoryIndex categories() {
        try {
            return new CategoryIndex(catalog.getCategoryTree());
        } catch (RuntimeException e) {
            log.warn("selection: category tree unavailable; topics stay unmapped");
            return CategoryIndex.empty();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
