package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 多仓选仓规则链（库存与仓储“选仓（订单寻源）”RuleChainSourcingStrategy）：纯计算，不访问数据库。
 *
 * <p>资格过滤中“启用、配送区域覆盖”由调用方在构造 {@link Site} 前完成（被排除的仓不进入本类）；行级的能力、服务覆盖、
 * 有无库存行与可分配量在这里按行判断。流程：
 *
 * <ol>
 *   <li>只有一个候选仓：直接在该仓分配，不足即缺货（第 0 步）。
 *   <li>先只用 GOODS 行：每一轮在未用过、且至少能整行承接一条剩余商品的仓中，按规则链（按配置顺序、跳过停用的规则）筛选，
 *       最后同分优先平台仓、再按仓库编号取第一个；选中的仓承接它能整行承接的全部剩余行。整单优先规则在没有仓能发全部剩余行时
 *       保留覆盖金额最多的仓（即拆仓的“主仓”）。同一卖家最多 maxPackages 个发货仓，超过的行记缺货。同一行不跨仓拆分。
 *   <li>安全库存兜底：开启且主商品有缺货时，PLATFORM 仓动用安全库存再选一次，能全部满足才采用（SELLER 仓始终不动用）。
 *   <li>再分配 GIFT 行：优先放在主商品行所在仓；不足时在已用仓（以及未满 maxPackages 时的新仓）中按同一规则链另选，仍不足记赠品缺货。
 * </ol>
 *
 * <p>为什么“整单优先”排在“就近”之前（04-库存“选仓规则”，参照 Shopify 默认订单路由）：一个包裹发完运费只付一次、买家只收一个包裹，
 * 比单件更近更重要；“货多优先”（覆盖天数）只用来在同分区的仓之间打破平局，库存均衡靠补货与安全库存保证。
 * 默认规则顺序见 {@link SourcingRuleCode}，运营可在后台调整顺序或停用；每条规则只在当前候选多于 1 个时执行，逐步收窄候选。
 * 最后的平手规则（平台仓优先、再按仓库编号）不可配置，保证结果确定、可复现——预演与实际预占才能对得上。
 *
 * <p>赠品为什么最后分配：赠品不参与“整单同仓”比较，不能因为赠品把主商品拉到更远的仓；只缺赠品不阻断下单（onlyGiftShort，
 * 交易据此调营销 dropGift，“赠品送完即止”；专题 13-赠品“库存与履约”）。
 */
public final class RuleChainSourcing {

    private RuleChainSourcing() {}

    /** 未配置销量（近 30 天无扣减）时的覆盖天数，视为“很长”。 */
    static final BigDecimal UNBOUNDED_DAYS = new BigDecimal("999999");

    /**
     * 待分配的行。
     *
     * @param amount 行金额（选主仓按覆盖金额）；预演没有金额时为空，按数量比较
     * @param requiredCapabilities 仓库须具备的能力（如 HAZMAT），可空
     * @param serviceType 带送装一体等服务的主商品行：仓库须支持该服务类型到仓提货，可空
     */
    public record Line(
            String orderNo,
            long itemId,
            boolean gift,
            Long parentItemId,
            long offerId,
            BigDecimal quantity,
            BigDecimal amount,
            Set<String> requiredCapabilities,
            String serviceType) {
        BigDecimal weight() {
            return amount != null ? amount : quantity;
        }
    }

    /**
     * 一个通过资格过滤的候选仓在本次请求下的事实（由调用方预先算好）。
     *
     * @param allocatable 各 offer 的可分配量（可售 − 安全库存）；没有库存行的 offer 不在 map 中
     * @param allocatableWithSafety 动用安全库存时的可分配量（= 可售）；SELLER 仓与 allocatable 相同
     * @param dailyVelocity 各 offer 近 30 天日均销量，可缺
     * @param serviceTypes 该仓对本次收货地可提供到仓提货的服务类型
     * @param provinceDays 该仓到收货省份的时效天数（中国站 NEAREST_PROVINCE，cn-#35）；没有收货区划代码或没配时效为空
     */
    public record Site(
            long warehouseId,
            String code,
            boolean platform,
            int zone,
            boolean beforeCutoff,
            int priority,
            Map<Long, BigDecimal> allocatable,
            Map<Long, BigDecimal> allocatableWithSafety,
            Map<Long, BigDecimal> dailyVelocity,
            Set<String> capabilities,
            Set<String> serviceTypes,
            Integer provinceDays) {

        public Site(
                long warehouseId,
                String code,
                boolean platform,
                int zone,
                boolean beforeCutoff,
                int priority,
                Map<Long, BigDecimal> allocatable,
                Map<Long, BigDecimal> allocatableWithSafety,
                Map<Long, BigDecimal> dailyVelocity,
                Set<String> capabilities,
                Set<String> serviceTypes) {
            this(
                    warehouseId,
                    code,
                    platform,
                    zone,
                    beforeCutoff,
                    priority,
                    allocatable,
                    allocatableWithSafety,
                    dailyVelocity,
                    capabilities,
                    serviceTypes,
                    null);
        }

        boolean eligible(Line l) {
            if (l.requiredCapabilities() != null && !capabilities.containsAll(l.requiredCapabilities())) {
                return false;
            }
            return l.serviceType() == null || serviceTypes.contains(l.serviceType());
        }
    }

    public record RuleConfig(SourcingRuleCode code, boolean enabled, Map<String, Object> params) {}

    public record Request(
            List<Line> lines,
            List<Site> sites,
            List<RuleConfig> rules,
            int maxPackages,
            boolean allowSafetyStockFallback) {}

    public record Allocation(Line line, long warehouseId) {}

    /** @param allocatable 该行能分到的最大数量（各仓扣除同单前序行后的最大可分配量） */
    public record Shortage(Line line, BigDecimal allocatable) {}

    public record Decision(String ruleCode, List<Long> keptWarehouseIds, String reason) {}

    public record Plan(
            List<Allocation> allocations,
            List<Shortage> goodsShortages,
            List<Shortage> giftShortages,
            boolean split,
            boolean fallbackUsed,
            List<Decision> trace) {
        public boolean fulfilled() {
            return goodsShortages.isEmpty() && giftShortages.isEmpty();
        }

        public boolean onlyGiftShort() {
            return goodsShortages.isEmpty() && !giftShortages.isEmpty();
        }

        public List<Long> warehouseIds() {
            return allocations.stream().map(Allocation::warehouseId).distinct().toList();
        }
    }

    /**
     * 执行规则链得到分配计划。先按“不动用安全库存”跑一遍；有主商品缺货且商家开启兜底时，再按“动用安全库存”跑一遍，
     * 只有第二遍主商品全部满足才采用（部分满足不值得动用安全库存），并在轨迹里记 SAFETY_STOCK_FALLBACK。
     */
    public static Plan plan(Request req) {
        Plan first = run(req, false);
        if (!first.goodsShortages().isEmpty() && req.allowSafetyStockFallback()) {
            Plan second = run(req, true);
            if (second.goodsShortages().isEmpty()) {
                List<Decision> trace = new ArrayList<>(first.trace());
                trace.add(new Decision("SAFETY_STOCK_FALLBACK", second.warehouseIds(), "retry using safety stock"));
                trace.addAll(second.trace());
                return new Plan(
                        second.allocations(),
                        second.goodsShortages(),
                        second.giftShortages(),
                        second.split(),
                        true,
                        trace);
            }
        }
        return first;
    }

    /**
     * 一次选仓（useSafety 为 true 时扣除安全库存后的可分配量）：只有一个候选仓时直接在该仓分配；多仓时每轮按规则链选一个仓，
     * 承接它能整行承接的全部剩余商品行（一行不跨仓拆），直到分完或达到发货仓上限。分不出去的商品行记缺货，赠品另行分配，
     * 结果带是否拆单与决策轨迹。
     */
    private static Plan run(Request req, boolean useSafety) {
        Map<Long, Map<Long, BigDecimal>> remaining = new HashMap<>();
        Map<Long, Site> byId = new HashMap<>();
        for (Site s : req.sites()) {
            remaining.put(s.warehouseId(), new HashMap<>(useSafety ? s.allocatableWithSafety() : s.allocatable()));
            byId.put(s.warehouseId(), s);
        }
        List<Decision> trace = new ArrayList<>();
        List<Allocation> allocations = new ArrayList<>();
        List<Shortage> goodsShort = new ArrayList<>();
        List<Shortage> giftShort = new ArrayList<>();
        LinkedHashSet<Long> used = new LinkedHashSet<>();
        int maxPackages = Math.max(1, req.maxPackages());

        List<Line> pending =
                new ArrayList<>(req.lines().stream().filter(l -> !l.gift()).toList());
        // 第 0 步：只有一个候选仓（一期常见情形）直接在该仓分配，不跑规则链，与迭代 1 单仓行为一致
        if (req.sites().size() == 1) {
            Site only = req.sites().getFirst();
            trace.add(new Decision("SINGLE_CANDIDATE", List.of(only.warehouseId()), "only one candidate warehouse"));
            for (Line l : cover(only, pending, remaining.get(only.warehouseId()))) {
                take(remaining.get(only.warehouseId()), l);
                allocations.add(new Allocation(l, only.warehouseId()));
                used.add(only.warehouseId());
            }
            pending.removeIf(l -> allocations.stream().anyMatch(a -> a.line() == l));
        } else {
            // 多仓：每一轮选一个仓承接它能整行承接的全部剩余行（一个仓 = 一个包裹 / 一张实物子单），直到分完或达到发货仓上限
            int round = 0;
            while (!pending.isEmpty() && used.size() < maxPackages) {
                round++;
                List<Line> lines = List.copyOf(pending);
                // 候选：本轮未用过、且至少能整行承接一条剩余行的仓（同一行不跨仓拆分）
                List<Site> candidates = req.sites().stream()
                        .filter(s -> !used.contains(s.warehouseId()))
                        .filter(s ->
                                !cover(s, lines, remaining.get(s.warehouseId())).isEmpty())
                        .toList();
                if (candidates.isEmpty()) {
                    break;
                }
                Site chosen = choose(req.rules(), candidates, lines, remaining, trace, "package " + round + ": ");
                for (Line l : cover(chosen, lines, remaining.get(chosen.warehouseId()))) {
                    take(remaining.get(chosen.warehouseId()), l);
                    allocations.add(new Allocation(l, chosen.warehouseId()));
                    pending.remove(l);
                }
                used.add(chosen.warehouseId());
            }
            if (!pending.isEmpty() && used.size() >= maxPackages) {
                trace.add(new Decision(
                        "MAX_PACKAGES", List.copyOf(used), "reached " + maxPackages + " shipping warehouses"));
            }
        }
        for (Line l : pending) {
            goodsShort.add(new Shortage(l, maxRemaining(req.sites(), remaining, l)));
        }

        allocateGifts(req, byId, remaining, allocations, used, maxPackages, trace, giftShort);
        boolean split =
                allocations.stream().map(Allocation::warehouseId).distinct().count() > 1;
        return new Plan(allocations, goodsShort, giftShort, split, false, trace);
    }

    /**
     * 赠品选仓：主商品所在仓优先（同包裹发出），不足再按同一规则链另选，仍受最多 maxPackages 个仓的限制；
     * 选不到的记为赠品缺货（不阻断下单，只返回 giftShortages）。直接修改 remaining / allocations / used / trace / giftShort。
     */
    private static void allocateGifts(
            Request req,
            Map<Long, Site> byId,
            Map<Long, Map<Long, BigDecimal>> remaining,
            List<Allocation> allocations,
            LinkedHashSet<Long> used,
            int maxPackages,
            List<Decision> trace,
            List<Shortage> giftShort) {
        Map<Long, Long> whByItem = new HashMap<>();
        allocations.forEach(a -> whByItem.put(a.line().itemId(), a.warehouseId()));
        for (Line g : req.lines().stream().filter(Line::gift).toList()) {
            // 主商品所在仓够分就放进去（同包裹发出，不增加包裹数）
            Long parentWh = g.parentItemId() == null ? null : whByItem.get(g.parentItemId());
            if (parentWh != null && fits(byId.get(parentWh), g, remaining.get(parentWh))) {
                take(remaining.get(parentWh), g);
                allocations.add(new Allocation(g, parentWh));
                continue;
            }
            // 否则另选：已用仓（不增加包裹）或未达上限时的新仓。赠品落到与主商品不同的仓时，交易计价（GiftStep）用同形的
            // previewSourcing 预演得到同一结果，把赠品单独成组（iteration-4 #280）
            List<Site> candidates = req.sites().stream()
                    .filter(s -> used.contains(s.warehouseId()) || used.size() < maxPackages)
                    .filter(s -> fits(s, g, remaining.get(s.warehouseId())))
                    .toList();
            if (candidates.isEmpty()) {
                giftShort.add(new Shortage(g, maxRemaining(req.sites(), remaining, g)));
                continue;
            }
            Site chosen = candidates.size() == 1
                    ? candidates.getFirst()
                    : choose(req.rules(), candidates, List.of(g), remaining, trace, "gift " + g.itemId() + ": ");
            take(remaining.get(chosen.warehouseId()), g);
            allocations.add(new Allocation(g, chosen.warehouseId()));
            used.add(chosen.warehouseId());
        }
    }

    /** 按规则链筛选候选仓，平手时优先平台仓、再按仓库编号；每条规则记一条决策。 */
    static Site choose(
            List<RuleConfig> rules,
            List<Site> candidates,
            List<Line> lines,
            Map<Long, Map<Long, BigDecimal>> remaining,
            List<Decision> trace,
            String prefix) {
        List<Site> kept = candidates;
        for (RuleConfig r : rules) {
            if (!r.enabled() || kept.size() <= 1) {
                continue;
            }
            Applied applied = apply(r, kept, lines, remaining);
            if (applied == null) {
                continue; // 规则对本次请求不适用（如美国站没有省份时效），不收窄、不记轨迹
            }
            kept = applied.kept();
            trace.add(new Decision(r.code().name(), ids(kept), prefix + applied.reason()));
        }
        List<Site> sorted = new ArrayList<>(kept);
        sorted.sort(Comparator.comparing((Site s) -> !s.platform()).thenComparing(Site::code));
        Site chosen = sorted.getFirst();
        if (kept.size() > 1) {
            trace.add(new Decision(
                    "TIEBREAK", List.of(chosen.warehouseId()), prefix + "platform warehouse first, then code"));
        }
        return chosen;
    }

    /** 规则结果；规则对本次请求不适用时 {@link #apply} 返回 null。 */
    private record Applied(List<Site> kept, String reason) {}

    private static Applied apply(
            RuleConfig rule, List<Site> sites, List<Line> lines, Map<Long, Map<Long, BigDecimal>> remaining) {
        return switch (rule.code()) {
            case WHOLE_ORDER -> {
                List<Site> whole = sites.stream()
                        .filter(s ->
                                cover(s, lines, remaining.get(s.warehouseId())).size() == lines.size())
                        .toList();
                if (!whole.isEmpty()) {
                    yield new Applied(whole, "can ship all remaining items");
                }
                yield new Applied(
                        best(sites, s -> covered(s, lines, remaining), Comparator.reverseOrder()),
                        "no warehouse ships everything; keep max covered amount");
            }
            case NEAREST_ZONE -> {
                int tolerance = intParam(rule.params(), "zoneTolerance", 0);
                int min = sites.stream().mapToInt(Site::zone).min().orElse(0);
                yield new Applied(
                        sites.stream().filter(s -> s.zone() <= min + tolerance).toList(),
                        "zone <= " + (min + tolerance));
            }
            case CUTOFF -> {
                List<Site> before = sites.stream().filter(Site::beforeCutoff).toList();
                yield before.isEmpty()
                        ? new Applied(sites, "none before cutoff")
                        : new Applied(before, "before today's cutoff");
            }
            case COVERAGE_DAYS ->
                new Applied(
                        best(sites, s -> coverageDays(s, lines, remaining), Comparator.reverseOrder()),
                        "longest stock coverage days");
            case WAREHOUSE_PRIORITY ->
                new Applied(
                        best(sites, s -> BigDecimal.valueOf(s.priority()), Comparator.naturalOrder()),
                        "highest warehouse priority");
            case NEAREST_PROVINCE -> {
                // 没配时效的仓排在配了的仓之后；所有候选都没配（或没有收货区划代码）时不适用
                int min = sites.stream()
                        .map(Site::provinceDays)
                        .filter(Objects::nonNull)
                        .mapToInt(Integer::intValue)
                        .min()
                        .orElse(-1);
                if (min < 0) {
                    yield null;
                }
                int tolerance = intParam(rule.params(), "dayTolerance", 0);
                yield new Applied(
                        sites.stream()
                                .filter(s -> s.provinceDays() != null && s.provinceDays() <= min + tolerance)
                                .toList(),
                        "province transit days <= " + (min + tolerance));
            }
        };
    }

    private static List<Site> best(List<Site> sites, Function<Site, BigDecimal> score, Comparator<BigDecimal> order) {
        BigDecimal top = sites.stream().map(score).min(order).orElseThrow();
        return sites.stream().filter(s -> score.apply(s).compareTo(top) == 0).toList();
    }

    /** 能整行承接的剩余行的金额（无金额按数量）合计。 */
    static BigDecimal covered(Site s, List<Line> lines, Map<Long, Map<Long, BigDecimal>> remaining) {
        return cover(s, lines, remaining.get(s.warehouseId())).stream()
                .map(Line::weight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 覆盖天数：该仓能承接的行涉及的 offer，可分配量合计 ÷ 日均销量合计；没有销量视为很长。 */
    static BigDecimal coverageDays(Site s, List<Line> lines, Map<Long, Map<Long, BigDecimal>> remaining) {
        Set<Long> offers = new LinkedHashSet<>();
        cover(s, lines, remaining.get(s.warehouseId())).forEach(l -> offers.add(l.offerId()));
        BigDecimal stock = BigDecimal.ZERO;
        BigDecimal velocity = BigDecimal.ZERO;
        for (Long o : offers) {
            stock = stock.add(remaining.get(s.warehouseId()).getOrDefault(o, BigDecimal.ZERO));
            velocity = velocity.add(s.dailyVelocity().getOrDefault(o, BigDecimal.ZERO));
        }
        if (velocity.signum() <= 0) {
            return UNBOUNDED_DAYS;
        }
        return stock.divide(velocity, 3, RoundingMode.HALF_UP);
    }

    /** 按行顺序模拟消耗，返回该仓能整行承接的行（同一 offer 多行时扣除前序行）。 */
    static List<Line> cover(Site s, List<Line> lines, Map<Long, BigDecimal> remaining) {
        Map<Long, BigDecimal> left = new HashMap<>(remaining);
        List<Line> result = new ArrayList<>();
        for (Line l : lines) {
            if (!s.eligible(l)) {
                continue;
            }
            BigDecimal have = left.get(l.offerId());
            if (have != null && have.compareTo(l.quantity()) >= 0) {
                left.put(l.offerId(), have.subtract(l.quantity()));
                result.add(l);
            }
        }
        return result;
    }

    private static boolean fits(Site s, Line l, Map<Long, BigDecimal> remaining) {
        if (s == null || !s.eligible(l)) {
            return false;
        }
        BigDecimal have = remaining.get(l.offerId());
        return have != null && have.compareTo(l.quantity()) >= 0;
    }

    private static void take(Map<Long, BigDecimal> remaining, Line l) {
        remaining.merge(l.offerId(), l.quantity().negate(), BigDecimal::add);
    }

    private static BigDecimal maxRemaining(List<Site> sites, Map<Long, Map<Long, BigDecimal>> remaining, Line l) {
        return sites.stream()
                .filter(s -> s.eligible(l))
                .map(s -> remaining.get(s.warehouseId()).getOrDefault(l.offerId(), BigDecimal.ZERO))
                .max(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO)
                .max(BigDecimal.ZERO);
    }

    private static List<Long> ids(List<Site> sites) {
        return sites.stream().map(Site::warehouseId).toList();
    }

    static int intParam(Map<String, Object> params, String key, int dflt) {
        if (params == null || params.get(key) == null) {
            return dflt;
        }
        Object v = params.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(Objects.toString(v).trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }
}
