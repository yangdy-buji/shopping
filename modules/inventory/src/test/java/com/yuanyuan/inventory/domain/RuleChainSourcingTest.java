package com.yuanyuan.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Allocation;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Line;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Plan;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Request;
import com.yuanyuan.inventory.domain.RuleChainSourcing.RuleConfig;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Site;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 选仓规则链：设计“选仓规则”示例表（新泽西 / 德州 / 加州）与拆仓、赠品、兜底、规则顺序。 */
class RuleChainSourcingTest {

    static final long A = 1001, B = 1002, GIFT = 1003;
    static final long NJ = 1, TX = 2, CA = 3;

    static BigDecimal d(long v) {
        return BigDecimal.valueOf(v);
    }

    static Line goods(long itemId, long offerId, long qty, long amount) {
        return new Line("O1", itemId, false, null, offerId, d(qty), d(amount), Set.of(), null);
    }

    static Line gift(long itemId, long parentItemId, long offerId) {
        return new Line("O1", itemId, true, parentItemId, offerId, d(1), d(0), Set.of(), null);
    }

    static Site site(long id, String code, int zone, Map<Long, Long> stock) {
        return site(id, code, zone, true, 100, true, stock, Map.of());
    }

    static Site site(
            long id,
            String code,
            int zone,
            boolean cutoff,
            int priority,
            boolean platform,
            Map<Long, Long> stock,
            Map<Long, Long> velocity) {
        Map<Long, BigDecimal> alloc = new HashMap<>();
        stock.forEach((k, v) -> alloc.put(k, d(v)));
        Map<Long, BigDecimal> vel = new HashMap<>();
        velocity.forEach((k, v) -> vel.put(k, d(v)));
        return new Site(id, code, platform, zone, cutoff, priority, alloc, alloc, vel, Set.of(), Set.of());
    }

    static List<RuleConfig> defaults() {
        return SourcingRuleCode.DEFAULT_ORDER.stream()
                .map(c -> new RuleConfig(c, true, Map.of()))
                .toList();
    }

    static Plan plan(List<Line> lines, List<Site> sites) {
        return RuleChainSourcing.plan(new Request(lines, sites, defaults(), 3, false));
    }

    static Map<Long, Long> whOf(Plan p) {
        Map<Long, Long> m = new HashMap<>();
        for (Allocation a : p.allocations()) {
            m.put(a.line().itemId(), a.warehouseId());
        }
        return m;
    }

    static Site provinceSite(long id, String code, Integer days, Map<Long, Long> stock) {
        Map<Long, BigDecimal> alloc = new HashMap<>();
        stock.forEach((k, v) -> alloc.put(k, d(v)));
        return new Site(
                id,
                code,
                true,
                com.yuanyuan.inventory.domain.ZoneEstimator.UNKNOWN,
                true,
                100,
                alloc,
                alloc,
                Map.of(),
                Set.of(),
                Set.of(),
                days);
    }

    /** 中国站按省份就近（C3-3c，cn-#35）：时效天数最小的仓；没配时效的仓排后；都没配时不适用、不记轨迹；容差参数。 */
    @Test
    void nearestProvincePicksShortestTransitAndSkipsWithoutData() {
        List<RuleConfig> cn = SourcingRuleCode.CN_DEFAULT_ORDER.stream()
                .map(c -> new RuleConfig(c, true, Map.of()))
                .toList();
        List<Line> lines = List.of(goods(1, A, 1, 50));
        // 杭州仓到浙江 1 天、成都仓 3 天、没配时效的上海仓（编号最小，平手规则本会选它）
        Plan p = RuleChainSourcing.plan(new Request(
                lines,
                List.of(
                        provinceSite(NJ, "A-SH", null, Map.of(A, 5L)),
                        provinceSite(TX, "B-HZ", 1, Map.of(A, 5L)),
                        provinceSite(CA, "C-CD", 3, Map.of(A, 5L))),
                cn,
                3,
                false));
        assertThat(whOf(p)).containsEntry(1L, TX);
        assertThat(p.trace())
                .anySatisfy(d -> assertThat(d.ruleCode()).isEqualTo("NEAREST_PROVINCE"))
                .filteredOn(d -> d.ruleCode().equals("NEAREST_PROVINCE"))
                .singleElement()
                .satisfies(d -> assertThat(d.keptWarehouseIds()).containsExactly(TX));
        // 容差 2 天：杭州、成都都保留，再按后续规则（同分 → 编号）
        Plan tolerant = RuleChainSourcing.plan(new Request(
                lines,
                List.of(provinceSite(TX, "B-HZ", 1, Map.of(A, 5L)), provinceSite(CA, "A-CD", 3, Map.of(A, 5L))),
                List.of(new RuleConfig(SourcingRuleCode.NEAREST_PROVINCE, true, Map.of("dayTolerance", 2))),
                3,
                false));
        assertThat(whOf(tolerant)).containsEntry(1L, CA);
        // 都没配时效（美国站或没有收货区划代码）：不收窄、不记轨迹
        Plan none = RuleChainSourcing.plan(new Request(
                lines,
                List.of(provinceSite(TX, "B-HZ", null, Map.of(A, 5L)), provinceSite(CA, "A-CD", null, Map.of(A, 5L))),
                cn,
                3,
                false));
        assertThat(none.trace()).noneMatch(d -> d.ruleCode().equals("NEAREST_PROVINCE"));
        // 默认顺序：美国站五条不变，中国站以按省份就近代替运费分区
        assertThat(SourcingRuleCode.DEFAULT_ORDER)
                .containsExactly(
                        SourcingRuleCode.WHOLE_ORDER,
                        SourcingRuleCode.NEAREST_ZONE,
                        SourcingRuleCode.CUTOFF,
                        SourcingRuleCode.COVERAGE_DAYS,
                        SourcingRuleCode.WAREHOUSE_PRIORITY);
        assertThat(SourcingRuleCode.CN_DEFAULT_ORDER)
                .contains(SourcingRuleCode.NEAREST_PROVINCE)
                .doesNotContain(SourcingRuleCode.NEAREST_ZONE);
    }

    @Test
    void allHaveEverythingPicksNearest() {
        Plan p = plan(
                List.of(goods(1, A, 1, 50), goods(2, B, 1, 30)),
                List.of(
                        site(NJ, "NJ1", 2, Map.of(A, 5L, B, 5L)),
                        site(TX, "TX1", 5, Map.of(A, 5L, B, 5L)),
                        site(CA, "CA1", 8, Map.of(A, 5L, B, 5L))));
        assertThat(whOf(p)).containsEntry(1L, NJ).containsEntry(2L, NJ);
        assertThat(p.split()).isFalse();
        assertThat(p.trace()).extracting(RuleChainSourcing.Decision::ruleCode).contains("WHOLE_ORDER", "NEAREST_ZONE");
    }

    @Test
    void wholeOrderBeatsNearest() {
        Plan p = plan(
                List.of(goods(1, A, 1, 50), goods(2, B, 1, 30)),
                List.of(
                        site(NJ, "NJ1", 2, Map.of(A, 5L)),
                        site(TX, "TX1", 5, Map.of(A, 5L, B, 5L)),
                        site(CA, "CA1", 8, Map.of(A, 5L, B, 5L))));
        assertThat(whOf(p)).containsEntry(1L, TX).containsEntry(2L, TX);
    }

    @Test
    void sameZoneTieUsesCutoffThenCoverageDays() {
        List<Line> lines = List.of(goods(1, A, 1, 50));
        Plan cutoff = plan(
                lines,
                List.of(
                        site(NJ, "NJ1", 2, false, 100, true, Map.of(A, 5L), Map.of()),
                        site(TX, "TX1", 2, true, 100, true, Map.of(A, 5L), Map.of())));
        assertThat(whOf(cutoff)).containsEntry(1L, TX);

        Plan coverage = plan(
                lines,
                List.of(
                        site(NJ, "NJ1", 2, true, 100, true, Map.of(A, 10L), Map.of(A, 5L)),
                        site(TX, "TX1", 2, true, 100, true, Map.of(A, 30L), Map.of(A, 5L))));
        assertThat(whOf(coverage)).containsEntry(1L, TX);

        Plan priority = plan(
                lines,
                List.of(
                        site(NJ, "NJ1", 2, true, 50, true, Map.of(A, 10L), Map.of(A, 5L)),
                        site(TX, "TX1", 2, true, 100, true, Map.of(A, 10L), Map.of(A, 5L))));
        assertThat(whOf(priority)).containsEntry(1L, NJ);

        Plan platformThenCode = plan(
                lines,
                List.of(
                        site(NJ, "B1", 2, true, 100, false, Map.of(A, 10L), Map.of()),
                        site(TX, "C1", 2, true, 100, true, Map.of(A, 10L), Map.of()),
                        site(CA, "A1", 2, true, 100, true, Map.of(A, 10L), Map.of())));
        assertThat(whOf(platformThenCode)).containsEntry(1L, CA);
        assertThat(platformThenCode.trace())
                .extracting(RuleChainSourcing.Decision::ruleCode)
                .contains("TIEBREAK");
    }

    @Test
    void splitsWhenNoWarehouseHasEverythingPrimaryByAmount() {
        Plan p = plan(
                List.of(goods(1, A, 1, 80), goods(2, B, 1, 20)),
                List.of(
                        site(NJ, "NJ1", 2, Map.of(B, 5L)),
                        site(TX, "TX1", 5, Map.of(A, 5L)),
                        site(CA, "CA1", 8, Map.of(A, 5L, B, 0L))));
        assertThat(p.split()).isTrue();
        assertThat(whOf(p)).containsEntry(1L, TX).containsEntry(2L, NJ);
        assertThat(p.goodsShortages()).isEmpty();
    }

    @Test
    void maxPackagesLimitsSplitAndRecordsShortage() {
        List<Line> lines = List.of(goods(1, A, 1, 30), goods(2, B, 1, 20), goods(3, GIFT, 1, 10));
        List<Site> sites = List.of(
                site(NJ, "NJ1", 2, Map.of(A, 5L)),
                site(TX, "TX1", 5, Map.of(B, 5L)),
                site(CA, "CA1", 8, Map.of(GIFT, 5L)));
        Plan two = RuleChainSourcing.plan(new Request(lines, sites, defaults(), 2, false));
        assertThat(two.goodsShortages()).extracting(s -> s.line().itemId()).containsExactly(3L);
        assertThat(two.trace()).extracting(RuleChainSourcing.Decision::ruleCode).contains("MAX_PACKAGES");
        Plan three = RuleChainSourcing.plan(new Request(lines, sites, defaults(), 3, false));
        assertThat(three.fulfilled()).isTrue();
        assertThat(three.warehouseIds()).hasSize(3);
    }

    @Test
    void singleCandidateShortageReportsAllocatable() {
        Plan p = plan(List.of(goods(1, A, 3, 30), goods(2, A, 3, 30)), List.of(site(NJ, "NJ1", 2, Map.of(A, 4L))));
        assertThat(p.allocations()).hasSize(1);
        assertThat(p.goodsShortages()).singleElement().satisfies(s -> {
            assertThat(s.line().itemId()).isEqualTo(2L);
            assertThat(s.allocatable()).isEqualByComparingTo("1");
        });
        assertThat(p.trace()).extracting(RuleChainSourcing.Decision::ruleCode).containsExactly("SINGLE_CANDIDATE");
    }

    @Test
    void giftPrefersParentWarehouseElseAnotherElseShort() {
        List<Site> sites =
                List.of(site(NJ, "NJ1", 2, Map.of(A, 5L, GIFT, 1L)), site(TX, "TX1", 5, Map.of(A, 5L, GIFT, 5L)));
        Plan same = plan(List.of(goods(1, A, 1, 50), gift(2, 1, GIFT)), sites);
        assertThat(whOf(same)).containsEntry(2L, NJ);

        Plan other = plan(List.of(goods(1, A, 1, 50), gift(2, 1, GIFT), gift(3, 1, GIFT)), sites);
        assertThat(whOf(other)).containsEntry(2L, NJ).containsEntry(3L, TX);
        assertThat(other.split()).isTrue();

        Plan shortGift = plan(List.of(goods(1, A, 1, 50), gift(2, 1, B)), sites);
        assertThat(shortGift.onlyGiftShort()).isTrue();
        assertThat(shortGift.giftShortages())
                .singleElement()
                .satisfies(s -> assertThat(s.line().itemId()).isEqualTo(2L));
    }

    @Test
    void giftDoesNotPullGoodsToFartherWarehouse() {
        // 只有 TX 有赠品，但主商品仍选最近的 NJ
        Plan p = plan(
                List.of(goods(1, A, 1, 50), gift(2, 1, GIFT)),
                List.of(site(NJ, "NJ1", 2, Map.of(A, 5L)), site(TX, "TX1", 5, Map.of(A, 5L, GIFT, 5L))));
        assertThat(whOf(p)).containsEntry(1L, NJ).containsEntry(2L, TX);
    }

    @Test
    void safetyStockFallbackOnlyWhenEnabledAndSufficient() {
        Site withSafety =
                new Site(NJ, "NJ1", true, 2, true, 100, Map.of(A, d(0)), Map.of(A, d(3)), Map.of(), Set.of(), Set.of());
        Site other = site(TX, "TX1", 5, Map.of(B, 5L));
        List<Line> lines = List.of(goods(1, A, 2, 50));
        Plan off = RuleChainSourcing.plan(new Request(lines, List.of(withSafety, other), defaults(), 3, false));
        assertThat(off.goodsShortages()).hasSize(1);
        Plan on = RuleChainSourcing.plan(new Request(lines, List.of(withSafety, other), defaults(), 3, true));
        assertThat(on.fallbackUsed()).isTrue();
        assertThat(whOf(on)).containsEntry(1L, NJ);
        Plan tooMuch = RuleChainSourcing.plan(
                new Request(List.of(goods(1, A, 9, 50)), List.of(withSafety, other), defaults(), 3, true));
        assertThat(tooMuch.fallbackUsed()).isFalse();
    }

    @Test
    void capabilityAndServiceEligibilityPerLine() {
        Line hazmat = new Line("O1", 1, false, null, A, d(1), d(10), Set.of("HAZMAT"), null);
        Line install = new Line("O1", 2, false, null, B, d(1), d(10), Set.of(), "DELIVERY_INSTALL");
        Site plain = site(NJ, "NJ1", 1, Map.of(A, 5L, B, 5L));
        Site capable = new Site(
                TX,
                "TX1",
                true,
                6,
                true,
                100,
                Map.of(A, d(5), B, d(5)),
                Map.of(A, d(5), B, d(5)),
                Map.of(),
                Set.of("HAZMAT"),
                Set.of("DELIVERY_INSTALL"));
        Plan p = plan(List.of(hazmat, install), List.of(plain, capable));
        assertThat(whOf(p)).containsEntry(1L, TX).containsEntry(2L, TX);
    }

    @Test
    void ruleOrderAndDisabledRulesAreRespected() {
        List<Line> lines = List.of(goods(1, A, 1, 50));
        List<Site> sites = List.of(
                site(NJ, "NJ1", 2, true, 100, true, Map.of(A, 5L), Map.of()),
                site(TX, "TX1", 6, true, 10, true, Map.of(A, 5L), Map.of()));
        List<RuleConfig> priorityFirst = List.of(
                new RuleConfig(SourcingRuleCode.WAREHOUSE_PRIORITY, true, Map.of()),
                new RuleConfig(SourcingRuleCode.NEAREST_ZONE, true, Map.of()));
        assertThat(whOf(RuleChainSourcing.plan(new Request(lines, sites, priorityFirst, 3, false))))
                .containsEntry(1L, TX);
        List<RuleConfig> zoneDisabled = List.of(
                new RuleConfig(SourcingRuleCode.NEAREST_ZONE, false, Map.of()),
                new RuleConfig(SourcingRuleCode.WAREHOUSE_PRIORITY, true, Map.of()));
        assertThat(whOf(RuleChainSourcing.plan(new Request(lines, sites, zoneDisabled, 3, false))))
                .containsEntry(1L, TX);
        List<RuleConfig> tolerance = List.of(
                new RuleConfig(SourcingRuleCode.NEAREST_ZONE, true, Map.of("zoneTolerance", "4")),
                new RuleConfig(SourcingRuleCode.WAREHOUSE_PRIORITY, true, Map.of()));
        assertThat(whOf(RuleChainSourcing.plan(new Request(lines, sites, tolerance, 3, false))))
                .containsEntry(1L, TX);
    }

    @Test
    void wholeOrderDisabledPicksNearestThenFillsRest() {
        List<RuleConfig> rules = List.of(
                new RuleConfig(SourcingRuleCode.WHOLE_ORDER, false, Map.of()),
                new RuleConfig(SourcingRuleCode.NEAREST_ZONE, true, Map.of()));
        Plan p = RuleChainSourcing.plan(new Request(
                List.of(goods(1, A, 1, 50), goods(2, B, 1, 50)),
                List.of(site(NJ, "NJ1", 2, Map.of(A, 5L)), site(TX, "TX1", 5, Map.of(A, 5L, B, 5L))),
                rules,
                3,
                false));
        assertThat(whOf(p)).containsEntry(1L, NJ).containsEntry(2L, TX);
    }

    @Test
    void previewLinesWithoutAmountUseQuantity() {
        Line l1 = new Line(null, 0, false, null, A, d(5), null, Set.of(), null);
        Line l2 = new Line(null, 1, false, null, B, d(1), null, Set.of(), null);
        Plan p = plan(List.of(l1, l2), List.of(site(NJ, "NJ1", 2, Map.of(B, 5L)), site(TX, "TX1", 5, Map.of(A, 5L))));
        assertThat(whOf(p)).containsEntry(0L, TX).containsEntry(1L, NJ);
    }

    @Test
    void parseRuleCodes() {
        assertThat(SourcingRuleCode.parse("CUTOFF")).isEqualTo(SourcingRuleCode.CUTOFF);
        assertThatThrownBy(() -> SourcingRuleCode.parse("FASTEST"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "INV_RULE_CHAIN_INVALID");
        assertThat(RuleChainSourcing.intParam(Map.of("x", 3), "x", 0)).isEqualTo(3);
        assertThat(RuleChainSourcing.intParam(Map.of("x", "bad"), "x", 7)).isEqualTo(7);
        assertThat(RuleChainSourcing.intParam(null, "x", 7)).isEqualTo(7);
    }

    @Test
    void serviceAreasMostSpecificWins() {
        List<ServiceAreas.Area> areas = List.of(
                ServiceAreas.normalize("STATE", "ca", false),
                ServiceAreas.normalize("ZIP3", "961", true),
                ServiceAreas.normalize("ZIP5", "96161", false));
        assertThat(ServiceAreas.covers(areas, "94107", "CA")).isTrue();
        assertThat(ServiceAreas.covers(areas, "96150", "CA")).isFalse();
        assertThat(ServiceAreas.covers(areas, "96161-1234", "CA")).isTrue();
        assertThat(ServiceAreas.covers(areas, "10001", "NY")).isFalse();
        assertThat(ServiceAreas.covers(List.of(), "10001", "NY")).isTrue();
        List<ServiceAreas.Area> onlyExcluded = List.of(ServiceAreas.normalize("STATE", "AK", true));
        assertThat(ServiceAreas.covers(onlyExcluded, "99501", "AK")).isFalse();
        assertThat(ServiceAreas.covers(onlyExcluded, "10001", "NY")).isTrue();
        assertThat(ServiceAreas.covers(onlyExcluded, "10001", null)).isTrue();
        assertThatThrownBy(() -> ServiceAreas.normalize("ZIP3", "9a1", false)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ServiceAreas.normalize("COUNTY", "x", false)).isInstanceOf(BizException.class);
    }

    @Test
    void zoneEstimatorBands() {
        assertThat(ZoneEstimator.zone("CA", "CA")).isEqualTo(1);
        assertThat(ZoneEstimator.zone("CA", "NY")).isEqualTo(8);
        assertThat(ZoneEstimator.zone("NJ", "NY")).isBetween(2, 3);
        assertThat(ZoneEstimator.zone("CA", "AE")).isEqualTo(ZoneEstimator.UNKNOWN);
        assertThat(ZoneEstimator.zone(null, "CA")).isEqualTo(ZoneEstimator.UNKNOWN);
        assertThat(ZoneEstimator.zoneForMiles(10)).isEqualTo(1);
        assertThat(ZoneEstimator.zoneForMiles(700)).isEqualTo(5);
        assertThat(ZoneEstimator.zoneForMiles(5000)).isEqualTo(8);
    }
}
