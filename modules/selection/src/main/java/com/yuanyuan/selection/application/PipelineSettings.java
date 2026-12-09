package com.yuanyuan.selection.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.selection.domain.HardFilters;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.domain.ScoreWeights;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 选品流水线的开关与参数（平台 SPI 计划 X2 步骤 9；sys_config 见 V202612229349，设计变更 platform-spi #616）。读不到或不合法时用缺省（与迁移的种子值相同）。
 */
@Component
public class PipelineSettings {

    private static final Logger log = LoggerFactory.getLogger(PipelineSettings.class);

    public static final String FLAG = "selection.pipeline";
    public static final String REPORT_FLAG = "selection.ai-report";

    private final FeatureFlags flags;
    private final SysConfig config;
    private final JsonMapper json = JsonMapper.builder().build();

    PipelineSettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    public boolean enabled() {
        return flags.isOn(SelectionSettings.FLAG) && flags.isOn(FLAG);
    }

    public boolean reportEnabled() {
        return flags.isOn(REPORT_FLAG);
    }

    public LandedCost.Params costParams() {
        return new LandedCost.Params(
                decimal("selection.cost.payment-fee-rate", "0.029"),
                Money.of(decimal("selection.cost.payment-fee-fixed", "0.30"), SiteContext.currency()),
                decimal("selection.cost.return-reserve-rate", "0.05"),
                Money.of(decimal("selection.cost.cac", "3.00"), SiteContext.currency()),
                decimal("selection.margin.floor", "0.30"),
                decimal("selection.price.max-markup", "4.0"));
    }

    public HardFilters.Limits limits() {
        return new HardFilters.Limits(
                ids("selection.blocked-category-ids"),
                Math.max(0, intValue("selection.stock.min", 50)),
                Math.max(1, intValue("selection.delivery.max-days", 8)),
                Math.max(1, intValue("selection.parcel.max-weight-g", 2268)),
                config.getString("selection.parcel.max-dims-mm", "457x356x254").strip());
    }

    public Set<Long> focusCategoryIds() {
        return ids("selection.focus-category-ids");
    }

    public Set<Long> supplierIds() {
        return ids("selection.supplier-ids");
    }

    public String referenceZip() {
        return config.getString("selection.quote.reference-zip", "90001").strip();
    }

    public String referenceState() {
        return config.getString("selection.quote.reference-state", "CA").strip();
    }

    public ScoreWeights weights() {
        String raw = config.getString("selection.score.weights", "");
        if (raw.isBlank()) {
            return ScoreWeights.defaults();
        }
        try {
            JsonNode n = json.readTree(raw);
            Map<String, BigDecimal> m = new LinkedHashMap<>();
            for (String d : ScoreWeights.DIMENSIONS) {
                JsonNode v = n.get(d);
                if (v != null && v.isNumber()) {
                    m.put(d, v.decimalValue());
                }
            }
            ScoreWeights w = ScoreWeights.of(m);
            if (w.fallback()) {
                log.warn("selection.score.weights is invalid (missing, negative or not summing to 1); using defaults");
            }
            return w;
        } catch (RuntimeException e) {
            log.warn("selection.score.weights is not valid JSON; using defaults");
            return new ScoreWeights(ScoreWeights.defaults().weights(), true);
        }
    }

    public int topicsPerDay() {
        return clamp(intValue("selection.topics.max-per-day", 30), 1, 200);
    }

    public int searchSize() {
        return clamp(intValue("selection.match.search-size", 20), 1, 100);
    }

    public int keepPerTopic() {
        return clamp(intValue("selection.match.keep", 3), 1, 10);
    }

    /** BATCH / SYNC。 */
    public String clusterMode() {
        return "SYNC"
                        .equalsIgnoreCase(config.getString("selection.cluster.mode", "BATCH")
                                .strip())
                ? "SYNC"
                : "BATCH";
    }

    /**
     * RUNNING 超过这么久没有写断点视为执行它的实例已中断，可被接管（全局 review，变更 iteration-5 #857）；
     * 要大于单步最长耗时（报告步骤前 N 名逐个调模型），缺省 180 分钟。
     */
    public int staleRunMinutes() {
        return clamp(intValue("selection.pipeline.stale-minutes", 180), 10, 1440);
    }

    public int batchTimeoutHours() {
        return clamp(intValue("selection.cluster.batch-timeout-hours", 6), 1, 24);
    }

    public int chunkSize() {
        return clamp(intValue("selection.cluster.chunk-size", 60), 5, 200);
    }

    public int suppressDays() {
        return clamp(intValue("selection.suppress-days", 30), 1, 365);
    }

    public int reportTopN() {
        return clamp(intValue("selection.report.top-n", 30), 0, 100);
    }

    public int reportMaxSearches() {
        return clamp(intValue("selection.report.max-searches", 5), 1, 20);
    }

    public int reportReuseDays() {
        return clamp(intValue("selection.report.reuse-days", 7), 0, 60);
    }

    public int dailyLimit() {
        return clamp(intValue("selection.recommend.daily-limit", 30), 1, 200);
    }

    /** 供应维 v2：供应商历史的统计天数（平台 SPI X4，#660）。 */
    public int supplierHistoryDays() {
        return clamp(intValue("selection.supplier-history.days", 90), 7, 92);
    }

    /** 供应维 v2：采购单数达到这个值才用供应商历史（样本太少不计）。 */
    public int supplierHistoryMinOrders() {
        return clamp(intValue("selection.supplier-history.min-orders", 10), 1, 10000);
    }

    public int retentionDays() {
        return Math.max(1, intValue("selection.signal.retention-days", 90));
    }

    private int intValue(String key, int def) {
        try {
            return config.getInt(key, def);
        } catch (RuntimeException e) {
            log.warn("sys_config {} is not an integer; using {}", key, def);
            return def;
        }
    }

    private BigDecimal decimal(String key, String def) {
        Optional<String> v = config.get(key).map(String::strip).filter(s -> !s.isEmpty());
        try {
            return new BigDecimal(v.orElse(def));
        } catch (NumberFormatException e) {
            log.warn("sys_config {} is not a decimal; using {}", key, def);
            return new BigDecimal(def);
        }
    }

    private Set<Long> ids(String key) {
        Set<Long> out = new LinkedHashSet<>();
        Arrays.stream(config.getString(key, "").split("[,\\s]+"))
                .map(String::strip)
                .filter(s -> s.matches("\\d{1,18}"))
                .map(Long::parseLong)
                .forEach(out::add);
        return out;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
