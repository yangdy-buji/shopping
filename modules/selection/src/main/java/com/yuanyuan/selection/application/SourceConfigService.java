package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.TrendSourceAdminApi;
import com.yuanyuan.selection.application.TrendSourceCatalog.Source;
import com.yuanyuan.selection.domain.SourceRules;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import com.yuanyuan.selection.infrastructure.SelectionRepository.ConfigRow;
import com.yuanyuan.spi.trend.ComplianceClass;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** {@link TrendSourceAdminApi} 实现与来源配置行的维护（平台 SPI 计划 X1 步骤 8）。 */
@Service
public class SourceConfigService implements TrendSourceAdminApi {

    private static final Logger log = LoggerFactory.getLogger(SourceConfigService.class);
    static final BigDecimal MAX_WEIGHT = BigDecimal.TEN;

    private final TrendSourceCatalog catalog;
    private final SelectionRepository repo;
    private final SelectionSettings settings;
    private final JsonMapper json = JsonMapper.builder().build();

    SourceConfigService(TrendSourceCatalog catalog, SelectionRepository repo, SelectionSettings settings) {
        this.catalog = catalog;
        this.repo = repo;
        this.settings = settings;
    }

    /** 已装配的来源各补一行配置，合规等级跟随提供方声明；返回已装配的来源。 */
    public List<Source> ensureConfigs() {
        List<Source> sources = catalog.installed();
        LocalDateTime now = now();
        for (Source s : sources) {
            String compliance = s.profile().compliance().name();
            String schedule = s.profile().compliance() == ComplianceClass.OPERATOR_IMPORT ? "MANUAL" : "DAILY";
            repo.insertDefault(s.code(), compliance, schedule, now);
            repo.syncCompliance(s.code(), compliance, now);
        }
        return sources;
    }

    @Override
    public boolean enabled() {
        return settings.enabled();
    }

    @Override
    public List<SourceView> listSources() {
        List<Source> sources = ensureConfigs();
        Map<String, ConfigRow> rows = new HashMap<>();
        repo.configs().forEach(r -> rows.put(r.sourceCode(), r));
        List<SourceView> out = new ArrayList<>();
        for (Source s : sources) {
            out.add(view(s, rows.get(s.code())));
            rows.remove(s.code());
        }
        // 配置还在、但提供方当前没装配（包被停用或加载失败）
        rows.values().forEach(r -> out.add(orphan(r)));
        return out;
    }

    @Override
    public SourceView updateSource(UpdateSourceCommand cmd) {
        if (!settings.enabled()) {
            throw new BizException(SelectionError.SEL_DISABLED);
        }
        Source s = catalog.find(cmd.code()).orElseThrow(() -> new BizException(SelectionError.SEL_SOURCE_NOT_FOUND));
        ensureConfigs();
        ConfigRow cur =
                repo.config(cmd.code()).orElseThrow(() -> new BizException(SelectionError.SEL_SOURCE_NOT_FOUND));
        ComplianceClass compliance = s.profile().compliance();
        BigDecimal weight = cmd.weight() == null ? cur.weight() : cmd.weight();
        if (weight.signum() < 0 || weight.compareTo(MAX_WEIGHT) > 0) {
            throw new BizException(SelectionError.SEL_SOURCE_WEIGHT_INVALID);
        }
        LocalDate today = settings.today();
        Long confirmedBy = cur.complianceConfirmedBy();
        LocalDateTime confirmedAt = cur.complianceConfirmedAt();
        boolean enabling = cmd.enabled() && !cur.enabled();
        if (enabling) {
            if (!cmd.complianceConfirmed()) {
                throw new BizException(SelectionError.SEL_SOURCE_COMPLIANCE_UNCONFIRMED);
            }
            confirmedBy = cmd.operatorId();
            confirmedAt = now();
        }
        String contractNo = blankToNull(cmd.contractNo());
        if (compliance == ComplianceClass.LICENSED_VENDOR
                && cmd.enabled()
                && (contractNo == null || SourceRules.contractExpired(compliance, cmd.contractExpiresAt(), today))) {
            throw new BizException(SelectionError.SEL_SOURCE_CONTRACT_REQUIRED);
        }
        String settingsJson = cmd.settings() == null
                ? cur.settingsJson()
                : json.writeValueAsString(new LinkedHashMap<>(cmd.settings()));
        int n = repo.updateConfig(
                cmd.code(),
                cmd.version(),
                cmd.enabled(),
                compliance.name(),
                confirmedBy,
                confirmedAt,
                weight,
                settingsJson,
                contractNo,
                cmd.contractExpiresAt(),
                cmd.operatorId(),
                now());
        if (n != 1) {
            throw new BizException(SelectionError.SEL_SOURCE_VERSION_CONFLICT);
        }
        log.info(
                "selection source {} updated by {}: enabled={} weight={}",
                cmd.code(),
                cmd.operatorId(),
                cmd.enabled(),
                weight);
        return view(s, repo.config(cmd.code()).orElseThrow());
    }

    @Override
    public List<CollectRunView> recentRuns(int limit) {
        return repo.recentRuns(Math.max(1, Math.min(200, limit))).stream()
                .map(r -> new CollectRunView(
                        r.bizDate(),
                        r.sourceCode(),
                        r.phase(),
                        r.status(),
                        r.signalCount(),
                        r.errorKind(),
                        r.attempts(),
                        instant(r.startedAt()),
                        instant(r.finishedAt())))
                .toList();
    }

    @Override
    public List<SignalView> recentSignals(String sourceCode, int limit) {
        return repo.recentSignals(sourceCode, Math.max(1, Math.min(200, limit))).stream()
                .map(r -> new SignalView(
                        r.id(),
                        r.sourceCode(),
                        r.bizDate(),
                        r.kind(),
                        r.text(),
                        r.metricType(),
                        r.rawValue(),
                        urls(r.evidenceJson()),
                        instant(r.observedAt())))
                .toList();
    }

    private SourceView view(Source s, ConfigRow r) {
        LocalDate today = settings.today();
        ComplianceClass compliance = s.profile().compliance();
        boolean schedulable = r != null
                && SourceRules.skipReason(r.enabled(), compliance, r.contractExpiresAt(), today)
                        .isEmpty();
        return new SourceView(
                s.code(),
                s.name(),
                s.platformDefault(),
                true,
                r != null && r.enabled(),
                List.copyOf(new TreeSet<>(s.capabilities())),
                s.profile().metricTypes().stream().map(Enum::name).sorted().toList(),
                compliance.name(),
                schedulable,
                s.profile().dataRetention().toDays(),
                s.profile().attributionRequired(),
                r == null ? BigDecimal.ONE : r.weight(),
                r == null ? Map.of() : settingsMap(r.settingsJson()),
                r == null ? null : r.contractNo(),
                r == null ? null : r.contractExpiresAt(),
                r != null && SourceRules.contractExpiringSoon(compliance, r.contractExpiresAt(), today),
                r == null ? null : r.complianceConfirmedBy(),
                r == null ? null : instant(r.complianceConfirmedAt()),
                r == null ? null : instant(r.lastRunAt()),
                r == null ? null : r.lastStatus(),
                r == null ? null : r.lastError(),
                r == null ? 0 : r.version());
    }

    private SourceView orphan(ConfigRow r) {
        return new SourceView(
                r.sourceCode(),
                r.sourceCode(),
                catalog.isPlatformDefault(r.sourceCode()),
                false,
                r.enabled(),
                List.of(),
                List.of(),
                r.complianceClass(),
                false,
                0,
                false,
                r.weight(),
                settingsMap(r.settingsJson()),
                r.contractNo(),
                r.contractExpiresAt(),
                false,
                r.complianceConfirmedBy(),
                instant(r.complianceConfirmedAt()),
                instant(r.lastRunAt()),
                r.lastStatus(),
                r.lastError(),
                r.version());
    }

    private Map<String, String> settingsMap(String text) {
        if (text == null || text.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> m = json.readValue(text, new TypeReference<Map<String, String>>() {});
            return m == null ? Map.of() : m;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private List<String> urls(String evidenceJson) {
        try {
            List<Map<String, String>> list =
                    json.readValue(evidenceJson, new TypeReference<List<Map<String, String>>>() {});
            return list == null
                    ? List.of()
                    : list.stream()
                            .map(m -> m.get("url"))
                            .filter(u -> u != null)
                            .toList();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(settings.clock().instant(), ZoneOffset.UTC);
    }

    Optional<ConfigRow> config(String code) {
        return repo.config(code);
    }
}
