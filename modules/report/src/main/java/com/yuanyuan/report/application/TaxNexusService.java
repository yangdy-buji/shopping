package com.yuanyuan.report.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.TaxNexusApi;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.FinanceRows.TaxDayTotal;
import com.yuanyuan.report.domain.TaxNexus;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link TaxNexusApi} 实现（变更 iteration-5 #254）。复用按州销售税的按日汇总；窗口按业务日。 */
@Service
class TaxNexusService implements TaxNexusApi {

    static final String THRESHOLDS = "tax.nexus.thresholds";
    static final String REGISTERED = "tax.registered-states";
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final CrossModuleQueries queries;
    private final SysConfig config;
    private final JsonMapper json;
    private final Clock clock;

    TaxNexusService(CrossModuleQueries queries, SysConfig config, JsonMapper json, Clock clock) {
        this.queries = queries;
        this.config = config;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public TaxNexusReport monitor() {
        LocalDate today = clock.instant().atZone(BUSINESS_ZONE).toLocalDate();
        LocalDate from = today.minusMonths(12).plusDays(1);
        Map<String, BigDecimal> sales = new HashMap<>();
        Map<String, Integer> orders = new HashMap<>();
        for (TaxDayTotal d : queries.taxDayTotals(BusinessDay.start(from), BusinessDay.end(today))) {
            if (d.state() == null || d.state().isBlank()) {
                continue;
            }
            String state = d.state().toUpperCase(Locale.ROOT);
            sales.merge(state, d.taxable().add(d.exempt()), BigDecimal::add);
            orders.merge(state, d.orders(), Integer::sum);
        }
        List<TaxNexus.StateTotal> totals = new ArrayList<>();
        sales.forEach(
                (state, amount) -> totals.add(new TaxNexus.StateTotal(state, amount, orders.getOrDefault(state, 0))));
        return new TaxNexusReport(from, today, TaxNexus.evaluate(totals, thresholds(), registered(), today));
    }

    TaxNexus.Thresholds thresholds() {
        JsonNode n = json.readTree(config.getString(THRESHOLDS, "{}"));
        Map<String, TaxNexus.Threshold> states = new HashMap<>();
        for (Map.Entry<String, JsonNode> e : n.path("states").properties()) {
            JsonNode v = e.getValue();
            states.put(
                    e.getKey().toUpperCase(Locale.ROOT),
                    new TaxNexus.Threshold(
                            v.hasNonNull("sales")
                                    ? new BigDecimal(v.get("sales").asString())
                                    : null,
                            v.hasNonNull("orders") ? v.get("orders").asInt() : null));
        }
        return new TaxNexus.Thresholds(
                new BigDecimal(n.path("defaultSales").asString("100000")),
                n.hasNonNull("defaultOrders") ? n.get("defaultOrders").asInt() : null,
                new BigDecimal(n.path("nearRatio").asString("0.8")),
                states);
    }

    Map<String, LocalDate> registered() {
        Map<String, LocalDate> out = new HashMap<>();
        for (JsonNode r : json.readTree(config.getString(REGISTERED, "[]"))) {
            out.put(
                    r.path("state").asString("").toUpperCase(Locale.ROOT),
                    LocalDate.parse(r.path("effectiveDate").asString()));
        }
        return out;
    }
}
