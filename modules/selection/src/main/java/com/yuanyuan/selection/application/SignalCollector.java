package com.yuanyuan.selection.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.application.TrendSourceCatalog.Source;
import com.yuanyuan.selection.application.sources.WebSearchTrendSource;
import com.yuanyuan.selection.domain.SourceRules;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import com.yuanyuan.selection.infrastructure.SelectionRepository.ConfigRow;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.VerifyQuery;
import com.yuanyuan.spi.trend.Window;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 每日信号采集（平台 SPI 计划 X1 步骤 7；选品页「架构与流程」第 1 步、「核心如何使用这些端口」）。任务 {@code selection.signal-collect} 与集成测试都调
 * {@link #collect(LocalDate)}；同一业务日重跑幂等（信号按来源、业务日、去重键唯一，采集记录覆盖并累加次数）。
 *
 * <ol>
 *   <li>总开关 {@code selection.enabled} 关闭 → 什么都不做；
 *   <li>补齐来源配置行（已装配的提供方各一行）；
 *   <li>发现：对启用、合规允许调度（OPERATOR_IMPORT 不调度；LICENSED_VENDOR 合同过期即自动停用并记 SKIPPED）且声明 DISCOVER 的来源，逐个分页到游标为空或达到
 *       声明的页数上限；网页搜索另受开关 {@code selection.source.websearch}；
 *   <li>验证：只能验证的来源（声明 VERIFY、没有 DISCOVER，如 YouTube）对当天各来源信号里出现最多的前 N 个主题
 *       （{@code selection.verify.max-keywords}）按单次上限分批验证；没有主题记 SKIPPED（NO_KEYWORDS）；
 *   <li>清理：全部来源保留 {@code selection.signal.retention-days}（90）天，来源条款更短的按来源期限。
 * </ol>
 * <b>每个来源独立 try / catch、独立事务</b>：外部调用在事务外，拿到结果后一个短事务落信号与采集记录；失败写 FAILED 与分类（{@code SpiException.Kind}），
 * 不影响其他来源。窗口：截至当天零点（站点业务日时区）的最近 7 天。
 */
@Service
public class SignalCollector {

    private static final Logger log = LoggerFactory.getLogger(SignalCollector.class);

    static final String REGION = "US";
    static final Duration WINDOW = Duration.ofDays(7);
    static final int PAGE_SIZE = 100;

    /** 一个来源当天的结果。 */
    public record Outcome(String sourceCode, String phase, String status, int signalCount, String errorKind) {}

    private final TrendSourceCatalog catalog;
    private final SourceConfigService configs;
    private final SelectionRepository repo;
    private final SignalWriter writer;
    private final SelectionSettings settings;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    SignalCollector(
            TrendSourceCatalog catalog,
            SourceConfigService configs,
            SelectionRepository repo,
            SignalWriter writer,
            SelectionSettings settings,
            IdGenerator ids,
            TransactionTemplate tx) {
        this.catalog = catalog;
        this.configs = configs;
        this.repo = repo;
        this.writer = writer;
        this.settings = settings;
        this.ids = ids;
        this.tx = tx;
    }

    /** 采集一个业务日；返回每个参与的来源的结果（未启用的来源不在内）。 */
    public List<Outcome> collect(LocalDate bizDate) {
        if (!settings.enabled()) {
            log.info("selection.signal-collect skipped: selection.enabled is off");
            return List.of();
        }
        List<Source> sources = configs.ensureConfigs();
        Map<String, ConfigRow> rows = new HashMap<>();
        repo.configs().forEach(r -> rows.put(r.sourceCode(), r));
        Instant to = bizDate.atStartOfDay(SelectionSettings.BUSINESS_ZONE).toInstant();
        Window window = new Window(to.minus(WINDOW), to);
        List<Outcome> out = new ArrayList<>();
        for (Source s : sources) {
            if (s.profile().has(SourceCapability.DISCOVER)) {
                schedulable(s, rows.get(s.code()), bizDate)
                        .ifPresent(cfg -> out.add(run(s, cfg, bizDate, "DISCOVER", () -> discover(s, cfg, window))));
            }
        }
        List<String> keywords = repo.topSubjects(bizDate, settings.verifyMaxKeywords());
        for (Source s : sources) {
            if (s.profile().has(SourceCapability.VERIFY) && !s.profile().has(SourceCapability.DISCOVER)) {
                Optional<ConfigRow> cfg = schedulable(s, rows.get(s.code()), bizDate);
                if (cfg.isEmpty()) {
                    continue;
                }
                if (keywords.isEmpty()) {
                    out.add(record(s.code(), bizDate, "VERIFY", "SKIPPED", 0, "NO_KEYWORDS", null, now()));
                    continue;
                }
                out.add(run(s, cfg.get(), bizDate, "VERIFY", () -> verify(s, cfg.get(), keywords, window)));
            }
        }
        purge(sources, bizDate);
        log.info("selection.signal-collect {}: {}", bizDate, out);
        return out;
    }

    /** 启用、合规允许、合同有效的配置；合同过期的顺带停用并记 SKIPPED。 */
    private Optional<ConfigRow> schedulable(Source s, ConfigRow cfg, LocalDate bizDate) {
        if (cfg == null) {
            return Optional.empty();
        }
        ComplianceClass compliance = s.profile().compliance();
        Optional<String> skip = SourceRules.skipReason(cfg.enabled(), compliance, cfg.contractExpiresAt(), bizDate);
        if (skip.isEmpty()) {
            return Optional.of(cfg);
        }
        if (skip.get().equals("CONTRACT_EXPIRED")) {
            tx.executeWithoutResult(st -> {
                repo.disableExpired(s.code(), now());
                writeRun(s.code(), bizDate, "DISCOVER", "SKIPPED", 0, "CONTRACT_EXPIRED", "contract expired", now());
            });
            log.warn("selection source {} disabled: licensed contract expired", s.code());
        }
        return Optional.empty();
    }

    private Outcome run(Source s, ConfigRow cfg, LocalDate bizDate, String phase, Supplier<List<TrendSignal>> fetch) {
        if (s.code().equals(WebSearchTrendSource.CODE) && !settings.websearchEnabled()) {
            return record(s.code(), bizDate, phase, "SKIPPED", 0, "FLAG_OFF", null, now());
        }
        LocalDateTime started = now();
        List<TrendSignal> signals;
        try {
            signals = fetch.get();
        } catch (RuntimeException e) {
            log.warn("selection source {} {} failed: {}", s.code(), phase, SourceRules.errorKind(e));
            return record(
                    s.code(),
                    bizDate,
                    phase,
                    "FAILED",
                    0,
                    SourceRules.errorKind(e),
                    SourceRules.errorDetail(e),
                    started);
        }
        Integer n = tx.execute(st -> {
            int inserted = writer.write(s.code(), bizDate, signals, 0, now());
            writeRun(s.code(), bizDate, phase, "SUCCEEDED", inserted, null, null, started);
            return inserted;
        });
        return new Outcome(s.code(), phase, "SUCCEEDED", n == null ? 0 : n, null);
    }

    private List<TrendSignal> discover(Source s, ConfigRow cfg, Window window) {
        Map<String, String> sourceSettings = settingsOf(cfg);
        int maxPages = s.profile().quota().maxDiscoverPages();
        List<TrendSignal> all = new ArrayList<>();
        Optional<String> cursor = Optional.empty();
        int pages = 0;
        do {
            Optional<String> c = cursor;
            Page<TrendSignal> page = catalog.call(
                    s,
                    sourceSettings,
                    CallBudget.unlimited(),
                    (p, ctx) ->
                            p.discover().orElseThrow().discover(ctx, new DiscoverQuery(REGION, window, PAGE_SIZE), c));
            all.addAll(page.items());
            cursor = page.nextCursor();
            pages++;
        } while (cursor.isPresent() && pages < maxPages);
        return all;
    }

    private List<TrendSignal> verify(Source s, ConfigRow cfg, List<String> keywords, Window window) {
        Map<String, String> sourceSettings = settingsOf(cfg);
        int chunk = s.profile().quota().maxKeywordsPerVerify();
        List<TrendSignal> all = new ArrayList<>();
        for (int i = 0; i < keywords.size(); i += chunk) {
            List<String> batch = keywords.subList(i, Math.min(keywords.size(), i + chunk));
            all.addAll(catalog.call(
                    s,
                    sourceSettings,
                    CallBudget.unlimited(),
                    (p, ctx) -> p.verify().orElseThrow().verify(ctx, new VerifyQuery(batch, REGION, window))));
        }
        return all;
    }

    private void purge(List<Source> sources, LocalDate bizDate) {
        int retention = settings.retentionDays();
        int deleted = repo.purgeBefore(null, bizDate.minusDays(retention));
        for (Source s : sources) {
            long days = s.profile().dataRetention().toDays();
            if (days > 0 && days < retention) {
                deleted += repo.purgeBefore(s.code(), bizDate.minusDays(days));
            }
        }
        if (deleted > 0) {
            log.info("selection signals purged: {}", deleted);
        }
    }

    private Outcome record(
            String code,
            LocalDate bizDate,
            String phase,
            String status,
            int count,
            String errorKind,
            String detail,
            LocalDateTime started) {
        tx.executeWithoutResult(st -> writeRun(code, bizDate, phase, status, count, errorKind, detail, started));
        return new Outcome(code, phase, status, count, errorKind);
    }

    private void writeRun(
            String code,
            LocalDate bizDate,
            String phase,
            String status,
            int count,
            String errorKind,
            String detail,
            LocalDateTime started) {
        LocalDateTime finished = now();
        repo.upsertRun(ids.nextId(), bizDate, code, phase, status, count, errorKind, detail, started, finished);
        String error = errorKind == null ? null : errorKind + (detail == null ? "" : " " + detail);
        repo.markLastRun(
                code, status, error == null || error.length() <= 255 ? error : error.substring(0, 255), finished);
    }

    Map<String, String> settingsOf(ConfigRow cfg) {
        if (cfg.settingsJson() == null || cfg.settingsJson().isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> m = json.readValue(cfg.settingsJson(), new TypeReference<Map<String, String>>() {});
            return m == null ? Map.of() : m;
        } catch (RuntimeException e) {
            log.warn("selection source {} settings are not a JSON object of strings; ignored", cfg.sourceCode());
            return Map.of();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(settings.clock().instant(), ZoneOffset.UTC);
    }
}
