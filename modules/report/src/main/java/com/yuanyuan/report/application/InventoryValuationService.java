package com.yuanyuan.report.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.InventoryValuationApi;
import com.yuanyuan.report.domain.InventoryReconRules;
import com.yuanyuan.report.domain.OpeningValuation;
import com.yuanyuan.report.infrastructure.readonly.InventoryReconQueries;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/** 期初库存估值补记试算（UAT E20，变更 iteration-5 #726）：只读快照取数 → {@link OpeningValuation#assess}。 */
@Service
class InventoryValuationService implements InventoryValuationApi {

    private final InventoryReconQueries queries;

    InventoryValuationService(InventoryReconQueries queries) {
        this.queries = queries;
    }

    @Override
    public OpeningValuationView openingBackfill() {
        InventoryReconQueries.OpeningFacts f = queries.openingFacts();
        InventoryReconQueries.Valuation v = f.valuation();
        BigDecimal tolerance = InventoryReconRules.valuationTolerance(v.costLines(), v.recomputedUnits());
        OpeningValuation.Assessment a =
                OpeningValuation.assess(f.lines(), f.alreadyPosted(), v.book(), v.stockValue(), tolerance);
        return new OpeningValuationView(
                f.ledgerStart(),
                components(f.lines()),
                Money.of(a.computed(), SiteContext.currency()),
                Money.of(a.alreadyPosted(), SiteContext.currency()),
                Money.of(a.remaining(), SiteContext.currency()),
                Money.of(a.currentGap(), SiteContext.currency()),
                Money.of(a.tolerance(), SiteContext.currency()),
                a.consistent(),
                a.applicable());
    }

    static List<OpeningComponent> components(List<OpeningValuation.Line> lines) {
        Map<String, long[]> rows = new TreeMap<>();
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        for (OpeningValuation.Line l : lines) {
            rows.computeIfAbsent(l.kind(), k -> new long[1])[0] += l.rows();
            BigDecimal[] s = sums.computeIfAbsent(l.kind(), k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            s[0] = s[0].add(l.quantity() == null ? BigDecimal.ZERO : l.quantity());
            s[1] = s[1].add(l.value() == null ? BigDecimal.ZERO : l.value());
        }
        List<OpeningComponent> out = new ArrayList<>();
        sums.forEach((kind, s) -> out.add(new OpeningComponent(
                kind,
                rows.get(kind)[0],
                s[0].setScale(3, RoundingMode.HALF_UP).toPlainString(),
                Money.of(s[1], SiteContext.currency()))));
        return out;
    }
}
