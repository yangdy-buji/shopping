package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.SignalImportApi;
import com.yuanyuan.selection.application.sources.ManualTrendSource;
import com.yuanyuan.selection.application.sources.PlatformContexts;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.InboundPayload;
import com.yuanyuan.spi.trend.TrendSignal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link SignalImportApi} 实现（平台 SPI 计划 X1 步骤 6）：经人工来源的导入端口解析，按去重键跨天幂等，一个事务落库。 */
@Service
class SignalImportService implements SignalImportApi {

    private static final Logger log = LoggerFactory.getLogger(SignalImportService.class);

    private final ManualTrendSource manual;
    private final SourceConfigService configs;
    private final SelectionRepository repo;
    private final SignalWriter writer;
    private final SelectionSettings settings;
    private final TransactionTemplate tx;

    SignalImportService(
            ManualTrendSource manual,
            SourceConfigService configs,
            SelectionRepository repo,
            SignalWriter writer,
            SelectionSettings settings,
            TransactionTemplate tx) {
        this.manual = manual;
        this.configs = configs;
        this.repo = repo;
        this.writer = writer;
        this.settings = settings;
        this.tx = tx;
    }

    @Override
    public ImportResult importSignals(long operatorId, List<ImportRow> rows) {
        if (rows == null || rows.isEmpty()) {
            throw new BizException(SelectionError.SEL_IMPORT_INVALID);
        }
        if (rows.size() > MAX_ROWS) {
            throw new BizException(SelectionError.SEL_IMPORT_TOO_LARGE);
        }
        StringBuilder csv = new StringBuilder();
        for (ImportRow r : rows) {
            csv.append(cell(r.keyword()))
                    .append(',')
                    .append(cell(r.link()))
                    .append(',')
                    .append(cell(r.note()))
                    .append('\n');
        }
        return importCsv(operatorId, csv.toString());
    }

    @Override
    public ImportResult importCsv(long operatorId, String csv) {
        if (!settings.enabled()) {
            throw new BizException(SelectionError.SEL_DISABLED);
        }
        if (csv == null || csv.isBlank()) {
            throw new BizException(SelectionError.SEL_IMPORT_INVALID);
        }
        if (csv.lines().filter(l -> !l.isBlank()).count() > MAX_ROWS + 1) {
            throw new BizException(SelectionError.SEL_IMPORT_TOO_LARGE);
        }
        configs.ensureConfigs();
        List<TrendSignal> parsed;
        int received;
        int rejected;
        try {
            parsed = manual.inbound()
                    .orElseThrow()
                    .parse(
                            PlatformContexts.of(
                                    ManualTrendSource.CODE, Map.of(), CallBudget.unlimited(), settings.clock()),
                            new InboundPayload(
                                    InboundPayload.CSV, csv, settings.clock().instant()));
            received = manual.lastRows();
            rejected = manual.lastRejected();
        } catch (SpiException e) {
            throw new BizException(SelectionError.SEL_IMPORT_INVALID);
        }
        if (parsed.isEmpty()) {
            throw new BizException(SelectionError.SEL_IMPORT_INVALID);
        }
        LocalDate today = settings.today();
        List<TrendSignal> fresh = parsed.stream()
                .filter(s -> !repo.signalExists(ManualTrendSource.CODE, s.dedupKey()))
                .toList();
        LocalDateTime now = LocalDateTime.ofInstant(settings.clock().instant(), ZoneOffset.UTC);
        Integer imported = tx.execute(st -> {
            int n = writer.write(ManualTrendSource.CODE, today, fresh, operatorId, now);
            repo.markLastRun(ManualTrendSource.CODE, "SUCCEEDED", null, now);
            return n;
        });
        int n = imported == null ? 0 : imported;
        int duplicates = received - rejected - n;
        log.info(
                "selection manual import by {}: rows={} imported={} duplicates={} rejected={}",
                operatorId,
                received,
                n,
                duplicates,
                rejected);
        return new ImportResult(received, n, duplicates, rejected);
    }

    private static String cell(String v) {
        String s = v == null ? "" : v.replace("\r", " ").replace("\n", " ");
        return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
