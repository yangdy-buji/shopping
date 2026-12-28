package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.RuleChainSourcing.RuleConfig;
import com.yuanyuan.inventory.domain.RuleChainSourcing.Site;
import com.yuanyuan.inventory.domain.ServiceAreas;
import com.yuanyuan.inventory.domain.SourcingRuleCode;
import com.yuanyuan.inventory.domain.WarehouseStatus;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 选仓的数据准备与执行：读取商家的仓库、配送区域、服务能力、库存行（真实选仓时按 (offer_id, warehouse_id) 升序加行锁）、
 * 日均销量与规则链配置，做仓库级资格过滤（启用、配送区域覆盖、有库存行），构造 {@link Site} 后交给 {@link RuleChainSourcing}。
 * sourceAndLock、previewSourcing、deductForReship、改派与模拟共用（展示与执行同一套判定）。
 *
 * <p>在交易链路中的位置：结算页 CONFIRM 计价（交易 SplitStep）调 previewSourcing（lock = false，结果缓存 5 分钟）预拆单；
 * 提交订单时交易 OrderPlacementService 调 sourceAndLock（lock = true）在同一本地事务内选仓并预占，实际分配与预演不同则交易整单回滚
 * 让买家重新确认（变更 iteration-2 #86）。两者走同一条规则链，所以库存没变时结果一致。
 *
 * <p>资格过滤的分工（04-库存“选仓规则”第 1 步）：仓库级——启用、配送区域覆盖收货地（{@link ServiceAreas}）、对本次 offer 至少有一条库存行——
 * 在这里完成；行级——能力（危险品等）、送装服务覆盖、可分配量是否够整行——在 {@link RuleChainSourcing} 里按行判断。
 * 配送方资格（offer 允许的配送方）暂以“该 offer 在该仓有库存行”代替（变更 iteration-2 #40，待用户确认）。
 *
 * <p>并发：lock = true 时库存行按 (offer_id, warehouse_id) 升序 SELECT … FOR UPDATE，规则链在持锁期间基于锁定后的数量计算，
 * 预占的条件更新随后由 Allocations.applyPlan 按同一顺序执行——同一 offer 的并发下单在行锁上串行，不会超卖也不会死锁。
 */
@Component
class SourcingEngine {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final int DEFAULT_MAX_PACKAGES = 3;

    private final WarehouseMapper warehouses;
    private final StockMapper stocks;
    private final SourcingMapper mapper;
    private final StockLedger ledger;
    private final ShippingZoneService zones;
    private final Clock clock;

    SourcingEngine(
            WarehouseMapper warehouses,
            StockMapper stocks,
            SourcingMapper mapper,
            StockLedger ledger,
            ShippingZoneService zones,
            Clock clock) {
        this.warehouses = warehouses;
        this.stocks = stocks;
        this.mapper = mapper;
        this.ledger = ledger;
        this.zones = zones;
        this.clock = clock;
    }

    /**
     * @param state 收货州；为空时由邮编推导（previewSourcing 只有邮编，变更 #14）
     * @param lock 真实选仓（加行锁）；预演与模拟为 false
     * @param rulesOverride 模拟时试算未发布的规则，可空
     * @param regionCode 中国站收货地址 6 位行政区划代码（NEAREST_PROVINCE 按前两位查仓到省份的时效，cn-#35），美国站为空
     * @param fixedWarehouseId 只用这个仓（到店自提，cn-#144）；买家自己来取，不看配送区域。为空按规则链选仓
     */
    record Input(
            long sellerId,
            String zip,
            String state,
            List<RuleChainSourcing.Line> lines,
            boolean lock,
            List<RuleConfig> rulesOverride,
            String regionCode,
            Long fixedWarehouseId) {

        Input(
                long sellerId,
                String zip,
                String state,
                List<RuleChainSourcing.Line> lines,
                boolean lock,
                List<RuleConfig> rulesOverride,
                String regionCode) {
            this(sellerId, zip, state, lines, lock, rulesOverride, regionCode, null);
        }

        Input(
                long sellerId,
                String zip,
                String state,
                List<RuleChainSourcing.Line> lines,
                boolean lock,
                List<RuleConfig> rulesOverride) {
            this(sellerId, zip, state, lines, lock, rulesOverride, null, null);
        }
    }

    record Outcome(
            RuleChainSourcing.Plan plan,
            String shipToState,
            List<Map<String, Object>> candidates,
            List<Map<String, Object>> excluded,
            Map<String, StockRow> rows,
            Map<Long, WarehouseRow> warehouses,
            Map<Long, Integer> zones) {

        StockRow row(long offerId, long warehouseId) {
            return rows.get(key(offerId, warehouseId));
        }
    }

    static String key(long offerId, long warehouseId) {
        return offerId + ":" + warehouseId;
    }

    /**
     * 一次选仓：准备候选仓事实 → 执行规则链。无副作用（lock = true 时只加行锁，不改数量）；被排除的仓与原因、候选快照放进 Outcome，
     * 由调用方写选仓日志（sourcing_log，“为什么从这个仓发”）。
     */
    Outcome run(Input in) {
        // 预演只给邮编，州由 zip3_region 推导（配送区域的 STATE 级匹配需要）
        String state = in.state() != null && !in.state().isBlank() ? in.state() : zones.stateOfZip(in.zip());
        List<Long> offerIds = in.lines().stream()
                .map(RuleChainSourcing.Line::offerId)
                .distinct()
                .sorted()
                .toList();
        List<WarehouseRow> all = warehouses.ofSeller(in.sellerId());
        Map<Long, WarehouseRow> byId = new LinkedHashMap<>();
        all.forEach(w -> byId.put(w.id, w));
        List<Map<String, Object>> excluded = new ArrayList<>();
        List<WarehouseRow> eligible = in.fixedWarehouseId() == null
                ? eligible(all, byId, in.zip(), state, excluded)
                : all.stream()
                        .filter(w -> w.id.equals(in.fixedWarehouseId()) && WarehouseStatus.isActive(w.status))
                        .toList();
        Map<String, StockRow> rows = loadRows(in.sellerId(), offerIds, eligible, in.lock());
        Map<Long, Set<String>> serviceTypes = serviceTypes(eligible, in.zip());
        Map<String, BigDecimal> velocity = velocities(offerIds);
        Map<Long, Integer> provinceDays = provinceDays(eligible, in.regionCode());
        List<Site> sites = new ArrayList<>();
        List<Map<String, Object>> candidates = new ArrayList<>();
        Map<Long, Integer> zoneById = new HashMap<>();
        for (WarehouseRow w : eligible) {
            boolean platform = !"SELLER".equals(w.operatorType);
            SiteStock stock = siteStock(w, platform, offerIds, rows, velocity);
            if (stock.alloc().isEmpty()) {
                excluded.add(excludedEntry(w, "NO_STOCK"));
                continue;
            }
            // 运费分区：shipping_zone（发货邮编 → 收货邮编前三位）优先，查不到按州中心点距离估算（ZoneEstimator，变更 #43）
            int zone = in.zip() == null
                    ? com.yuanyuan.inventory.domain.ZoneEstimator.UNKNOWN
                    : zones.zone(w.postalCode, in.zip());
            zoneById.put(w.id, zone);
            boolean beforeCutoff = beforeCutoff(w);
            sites.add(site(w, platform, zone, beforeCutoff, stock, serviceTypes, provinceDays));
            candidates.add(candidate(w, zone, beforeCutoff, stock.allocView(), provinceDays));
        }
        Settings settings = settings(in.sellerId());
        List<RuleConfig> rules = in.rulesOverride() != null ? in.rulesOverride() : rules(in.sellerId());
        RuleChainSourcing.Plan plan = RuleChainSourcing.plan(new RuleChainSourcing.Request(
                in.lines(), sites, rules, settings.maxPackages(), settings.allowSafetyStockFallback()));
        return new Outcome(plan, state, candidates, excluded, rows, byId, zoneById);
    }

    /** 一个仓上各 offer 的可分配量（不动用 / 动用安全库存）、30 天日均销量与选仓日志用的可分配量快照。 */
    private record SiteStock(
            Map<Long, BigDecimal> alloc,
            Map<Long, BigDecimal> withSafety,
            Map<Long, BigDecimal> vel,
            Map<String, Object> allocView) {}

    /** 读各 (offer, 仓) 的 30 天日均销量；没有 offer 时不查。 */
    private Map<String, BigDecimal> velocities(List<Long> offerIds) {
        Map<String, BigDecimal> velocity = new HashMap<>();
        if (!offerIds.isEmpty()) {
            for (SourcingMapper.VelocityRow v : mapper.velocities(offerIds)) {
                velocity.put(key(v.offerId, v.warehouseId), v.avgDaily30d);
            }
        }
        return velocity;
    }

    /** 汇总一个仓上有库存行的各 offer 的可分配量与销量；没有库存行的 offer 跳过。 */
    private static SiteStock siteStock(
            WarehouseRow w,
            boolean platform,
            List<Long> offerIds,
            Map<String, StockRow> rows,
            Map<String, BigDecimal> velocity) {
        Map<Long, BigDecimal> alloc = new HashMap<>();
        Map<Long, BigDecimal> withSafety = new HashMap<>();
        Map<Long, BigDecimal> vel = new HashMap<>();
        Map<String, Object> allocView = new LinkedHashMap<>();
        for (Long o : offerIds) {
            StockRow r = rows.get(key(o, w.id));
            if (r == null) {
                continue;
            }
            // 可分配量 = 可售 − 安全库存；动用安全库存的口径只在规则链“安全库存兜底”时使用
            BigDecimal a = r.levels().allocatable(false);
            alloc.put(o, a);
            // SELLER 仓（声明库存）始终不动用安全库存
            withSafety.put(o, platform ? r.levels().allocatable(true) : a);
            BigDecimal v = velocity.get(key(o, w.id));
            if (v != null) {
                vel.put(o, v);
            }
            allocView.put(String.valueOf(o), plain(a));
        }
        return new SiteStock(alloc, withSafety, vel, allocView);
    }

    /** 组装规则链的候选仓（分区、截单、优先级缺省 100、可分配量、仓能力、服务类型、到省份时效）。 */
    private static Site site(
            WarehouseRow w,
            boolean platform,
            int zone,
            boolean beforeCutoff,
            SiteStock stock,
            Map<Long, Set<String>> serviceTypes,
            Map<Long, Integer> provinceDays) {
        return new Site(
                w.id,
                w.code,
                platform,
                zone,
                beforeCutoff,
                w.priority == null ? 100 : w.priority,
                stock.alloc(),
                stock.withSafety(),
                stock.vel(),
                WarehouseAdminService.capabilities(w.capabilities),
                serviceTypes.getOrDefault(w.id, Set.of()),
                provinceDays.get(w.id));
    }

    /** 选仓日志的候选仓快照，配了到省份时效的另记 provinceDays。 */
    private static Map<String, Object> candidate(
            WarehouseRow w,
            int zone,
            boolean beforeCutoff,
            Map<String, Object> allocView,
            Map<Long, Integer> provinceDays) {
        Map<String, Object> view = candidateView(w, zone, beforeCutoff, allocView);
        if (provinceDays.get(w.id) != null) {
            view.put("provinceDays", provinceDays.get(w.id));
        }
        return view;
    }

    /** 仓库级资格过滤：停用仓、配送区域不覆盖收货地（邮编 / 州）的仓排除并记原因（选仓日志 excluded）。 */
    private List<WarehouseRow> eligible(
            List<WarehouseRow> all,
            Map<Long, WarehouseRow> byId,
            String zip,
            String state,
            List<Map<String, Object>> excluded) {
        Map<Long, List<ServiceAreas.Area>> areas = new HashMap<>();
        if (!all.isEmpty()) {
            for (SourcingMapper.AreaRow a : mapper.areasOf(new ArrayList<>(byId.keySet()))) {
                areas.computeIfAbsent(a.warehouseId, k -> new ArrayList<>())
                        .add(new ServiceAreas.Area(
                                ServiceAreas.AreaType.valueOf(a.areaType),
                                a.areaCode,
                                Boolean.TRUE.equals(a.excluded)));
            }
        }
        List<WarehouseRow> eligible = new ArrayList<>();
        for (WarehouseRow w : all) {
            if (!WarehouseStatus.isActive(w.status)) {
                excluded.add(excludedEntry(w, "INACTIVE"));
            } else if (!ServiceAreas.covers(areas.get(w.id), zip, state)) {
                excluded.add(excludedEntry(w, "OUT_OF_SERVICE_AREA"));
            } else {
                eligible.add(w);
            }
        }
        return eligible;
    }

    /** 各仓到收货省份（区划代码前两位）的时效天数；不是 6 位区划代码或没配时效的仓不在结果中。 */
    private Map<Long, Integer> provinceDays(List<WarehouseRow> eligible, String regionCode) {
        Map<Long, Integer> result = new HashMap<>();
        if (regionCode == null || !regionCode.matches("\\d{6}") || eligible.isEmpty()) {
            return result;
        }
        List<Long> ids = eligible.stream().map(w -> w.id).toList();
        for (SourcingMapper.ProvinceTransitRow r : mapper.provinceTransit(ids, regionCode.substring(0, 2))) {
            result.put(r.warehouseId, r.transitDays);
        }
        return result;
    }

    /** 选仓日志里的候选仓快照（分区、截单、优先级、各 offer 可分配量）。 */
    private static Map<String, Object> candidateView(
            WarehouseRow w, int zone, boolean beforeCutoff, Map<String, Object> allocView) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("warehouseId", String.valueOf(w.id));
        c.put("code", w.code);
        c.put("operatorType", w.operatorType);
        c.put("zone", zone);
        c.put("beforeCutoff", beforeCutoff);
        c.put("priority", w.priority == null ? 100 : w.priority);
        c.put("allocatable", allocView);
        return c;
    }

    private Map<String, StockRow> loadRows(
            long sellerId, List<Long> offerIds, List<WarehouseRow> eligible, boolean lock) {
        Map<String, StockRow> rows = new HashMap<>();
        if (offerIds.isEmpty() || eligible.isEmpty()) {
            return rows;
        }
        List<StockRow> found = new ArrayList<>(stocks.selectList(new QueryWrapper<StockRow>()
                .eq("seller_id", sellerId)
                .in("offer_id", offerIds)
                .in("warehouse_id", eligible.stream().map(w -> w.id).toList())));
        found.sort(Comparator.comparingLong((StockRow r) -> r.offerId).thenComparingLong(r -> r.warehouseId));
        for (StockRow r : found) {
            StockRow row = lock ? ledger.lock(r.offerId, r.warehouseId) : r;
            if (row != null) {
                rows.put(key(row.offerId, row.warehouseId), row);
            }
        }
        return rows;
    }

    private Map<Long, Set<String>> serviceTypes(List<WarehouseRow> eligible, String zip) {
        Map<Long, Set<String>> result = new HashMap<>();
        if (eligible.isEmpty() || zip == null) {
            return result;
        }
        for (SourcingMapper.CapabilityRow c :
                mapper.capabilitiesOf(eligible.stream().map(w -> w.id).toList())) {
            if (!Boolean.TRUE.equals(c.enabled)) {
                continue;
            }
            List<String> prefixes = c.zipPrefixes == null
                    ? List.of()
                    : JSON.readValue(c.zipPrefixes, new TypeReference<List<String>>() {});
            if (prefixes.stream().anyMatch(zip::startsWith)) {
                result.computeIfAbsent(c.warehouseId, k -> new HashSet<>()).add(c.serviceType);
            }
        }
        return result;
    }

    /** 按仓库所在时区判断“今天还赶得上截单”；未配置截单时间或时区按赶不上处理（不因配置缺失而被优先选中）。 */
    boolean beforeCutoff(WarehouseRow w) {
        if (w.cutoffTime == null || w.timezone == null) {
            return false;
        }
        try {
            return LocalTime.ofInstant(clock.instant(), ZoneId.of(w.timezone)).isBefore(w.cutoffTime);
        } catch (java.time.DateTimeException e) {
            return false;
        }
    }

    record Settings(int maxPackages, boolean allowSafetyStockFallback, int version) {}

    /** 商家选仓设置：最多发货仓数（默认 3）、是否允许安全库存兜底（默认否）；未配置取默认值。 */
    Settings settings(long sellerId) {
        SourcingMapper.SettingRow s = mapper.setting(sellerId);
        if (s == null) {
            return new Settings(DEFAULT_MAX_PACKAGES, false, 0);
        }
        return new Settings(
                s.maxPackages == null ? DEFAULT_MAX_PACKAGES : s.maxPackages,
                Boolean.TRUE.equals(s.allowSafetyStockFallback),
                s.version == null ? 0 : s.version);
    }

    /** 商家规则链；未配置时按默认顺序全部启用。 */
    List<RuleConfig> rules(long sellerId) {
        List<SourcingMapper.RuleRow> rows = mapper.rules(sellerId);
        if (rows.isEmpty()) {
            return SourcingRuleCode.defaultOrder().stream()
                    .map(c -> new RuleConfig(c, true, Map.of()))
                    .toList();
        }
        List<RuleConfig> result = new ArrayList<>();
        for (SourcingMapper.RuleRow r : rows) {
            SourcingRuleCode code;
            try {
                code = SourcingRuleCode.valueOf(r.ruleCode);
            } catch (IllegalArgumentException e) {
                continue; // 旧版本遗留的未知规则不参与
            }
            result.add(new RuleConfig(code, Boolean.TRUE.equals(r.enabled), params(r.params)));
        }
        return result;
    }

    static Map<String, Object> params(String json) {
        if (json == null || json.isBlank() || "null".equals(json)) {
            return Map.of();
        }
        return JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
    }

    private static Map<String, Object> excludedEntry(WarehouseRow w, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("warehouseId", String.valueOf(w.id));
        m.put("code", w.code);
        m.put("reason", reason);
        return m;
    }

    static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
