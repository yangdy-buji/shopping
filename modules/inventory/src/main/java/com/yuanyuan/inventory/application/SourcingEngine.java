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
     */
    record Input(
            long sellerId,
            String zip,
            String state,
            List<RuleChainSourcing.Line> lines,
            boolean lock,
            List<RuleConfig> rulesOverride) {}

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

    Outcome run(Input in) {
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
        List<WarehouseRow> eligible = eligible(all, byId, in.zip(), state, excluded);
        Map<String, StockRow> rows = loadRows(in.sellerId(), offerIds, eligible, in.lock());
        Map<Long, Set<String>> serviceTypes = serviceTypes(eligible, in.zip());
        Map<String, BigDecimal> velocity = new HashMap<>();
        if (!offerIds.isEmpty()) {
            for (SourcingMapper.VelocityRow v : mapper.velocities(offerIds)) {
                velocity.put(key(v.offerId, v.warehouseId), v.avgDaily30d);
            }
        }
        List<Site> sites = new ArrayList<>();
        List<Map<String, Object>> candidates = new ArrayList<>();
        Map<Long, Integer> zoneById = new HashMap<>();
        for (WarehouseRow w : eligible) {
            Map<Long, BigDecimal> alloc = new HashMap<>();
            Map<Long, BigDecimal> withSafety = new HashMap<>();
            Map<Long, BigDecimal> vel = new HashMap<>();
            Map<String, Object> allocView = new LinkedHashMap<>();
            boolean platform = !"SELLER".equals(w.operatorType);
            for (Long o : offerIds) {
                StockRow r = rows.get(key(o, w.id));
                if (r == null) {
                    continue;
                }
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
            if (alloc.isEmpty()) {
                excluded.add(excludedEntry(w, "NO_STOCK"));
                continue;
            }
            int zone = in.zip() == null
                    ? com.yuanyuan.inventory.domain.ZoneEstimator.UNKNOWN
                    : zones.zone(w.postalCode, in.zip());
            zoneById.put(w.id, zone);
            boolean beforeCutoff = beforeCutoff(w);
            sites.add(new Site(
                    w.id,
                    w.code,
                    platform,
                    zone,
                    beforeCutoff,
                    w.priority == null ? 100 : w.priority,
                    alloc,
                    withSafety,
                    vel,
                    WarehouseAdminService.capabilities(w.capabilities),
                    serviceTypes.getOrDefault(w.id, Set.of())));
            candidates.add(candidateView(w, zone, beforeCutoff, allocView));
        }
        Settings settings = settings(in.sellerId());
        List<RuleConfig> rules = in.rulesOverride() != null ? in.rulesOverride() : rules(in.sellerId());
        RuleChainSourcing.Plan plan = RuleChainSourcing.plan(new RuleChainSourcing.Request(
                in.lines(), sites, rules, settings.maxPackages(), settings.allowSafetyStockFallback()));
        return new Outcome(plan, state, candidates, excluded, rows, byId, zoneById);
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
            return SourcingRuleCode.DEFAULT_ORDER.stream()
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
