package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.domain.LineItemType;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.ServiceAreas;
import com.yuanyuan.inventory.domain.SourcingRuleCode;
import com.yuanyuan.inventory.domain.WarehouseStatus;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 仓库主数据、配送区域、服务能力、选仓规则链、模拟与选仓日志（管理后台“仓库管理”“选仓规则”）。
 * 规则链与设置共用 sourcing_setting.version 做乐观锁；批量模拟用过去 N 天的选仓日志（订单的收货邮编与商品）按当前库存重放。
 */
@Service
class WarehouseAdminService implements WarehouseAdminApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final Set<String> TYPES = Set.of("SELF_OPERATED", "THIRD_PARTY", "SELLER_SITE");
    static final Set<String> OPERATOR_TYPES = Set.of("PLATFORM", "SELLER");
    static final Set<String> STATUSES =
            Arrays.stream(WarehouseStatus.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());
    static final Set<String> CAPABILITIES = Set.of("FOOD", "HAZMAT", "OVERSIZE", "TEMPERATURE_CONTROLLED");
    static final int MAX_PACKAGES_LIMIT = 3;
    /** 批量模拟最多重放的历史订单数。 */
    static final int HISTORY_SAMPLE_LIMIT = 500;

    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{1,31}");
    private static final Pattern STATE = Pattern.compile("[A-Z]{2}");
    private static final Pattern ZIP = Pattern.compile("\\d{5}(-\\d{4})?");

    private final WarehouseMapper warehouses;
    private final SourcingMapper sourcing;
    private final SourcingEngine engine;
    private final StockOrderService orders;
    private final StockMapper stocks;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    WarehouseAdminService(
            WarehouseMapper warehouses,
            SourcingMapper sourcing,
            SourcingEngine engine,
            StockOrderService orders,
            StockMapper stocks,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.stocks = stocks;
        this.events = events;
        this.warehouses = warehouses;
        this.sourcing = sourcing;
        this.engine = engine;
        this.orders = orders;
        this.ids = ids;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 仓库

    @Override
    @Transactional(readOnly = true)
    public List<WarehouseView> listWarehouses(long sellerId) {
        return warehouses.ofSeller(sellerId).stream().map(this::view).toList();
    }

    private WarehouseView view(WarehouseRow w) {
        return new WarehouseView(
                w.id,
                w.code,
                w.name,
                w.type,
                w.operatorType,
                new AddressDto(w.addressLine1, w.addressLine2, w.city, w.state, w.postalCode, w.country),
                w.timezone,
                w.cutoffTime,
                w.handlingDays == null ? 1 : w.handlingDays,
                capabilities(w.capabilities),
                warehouses.serviceAreas(w.id).stream()
                        .map(a -> new ServiceAreaDto(a.areaType, a.areaCode, Boolean.TRUE.equals(a.excluded)))
                        .toList(),
                w.priority == null ? 100 : w.priority,
                Boolean.TRUE.equals(w.isDefault),
                w.status,
                w.version == null ? 0 : w.version);
    }

    @Override
    @Transactional
    public long createWarehouse(SaveWarehouseCommand cmd) {
        WarehouseRow w = validated(cmd);
        w.code = normalizeCode(cmd.code());
        WarehouseRow prior = warehouses.byCode(cmd.sellerId(), w.code);
        if (prior != null) {
            // 幂等：同编码、同主要内容的重复创建返回已有 id；内容不同视为编码冲突
            if (Objects.equals(prior.name, w.name)
                    && Objects.equals(prior.type, w.type)
                    && Objects.equals(prior.operatorType, w.operatorType)
                    && Objects.equals(prior.postalCode, w.postalCode)) {
                return prior.id;
            }
            throw new BizException(InventoryError.INV_WAREHOUSE_CODE_DUPLICATE);
        }
        LocalDateTime now = now();
        w.id = ids.nextId();
        w.sellerId = cmd.sellerId();
        // 同一商家、同一运营方的第一个仓自动成为默认仓（每种 operatorType 须有一个默认仓）
        boolean makeDefault = cmd.isDefault() || warehouses.countDefaults(cmd.sellerId(), w.operatorType) == 0;
        w.isDefault = makeDefault;
        w.status = WarehouseStatus.ACTIVE.name();
        w.version = 0;
        w.deleted = false;
        w.createdAt = now;
        w.updatedAt = now;
        warehouses.insert(w);
        if (makeDefault) {
            warehouses.clearOtherDefaults(cmd.sellerId(), w.operatorType, w.id, now);
        }
        sourcing.insertReturnRuleIfAbsent(w.id, now);
        return w.id;
    }

    @Override
    @Transactional
    public void updateWarehouse(long warehouseId, SaveWarehouseCommand cmd, int expectedVersion) {
        WarehouseRow current = ofSeller(cmd.sellerId(), warehouseId);
        if (cmd.code() != null
                && !cmd.code().isBlank()
                && !normalizeCode(cmd.code()).equals(current.code)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Warehouse code cannot be changed.");
        }
        WarehouseRow w = validated(cmd);
        boolean wasDefault = Boolean.TRUE.equals(current.isDefault);
        if (wasDefault && (!cmd.isDefault() || !Objects.equals(current.operatorType, w.operatorType))) {
            // 不能直接取消默认或把默认仓改成另一种运营方：先把另一个仓设为默认
            throw new BizException(InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED);
        }
        if (cmd.isDefault() && !WarehouseStatus.isActive(current.status)) {
            throw new BizException(
                    InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED, "A default warehouse must be active.");
        }
        LocalDateTime now = now();
        w.id = warehouseId;
        w.isDefault = cmd.isDefault();
        w.updatedAt = now;
        if (warehouses.updateGuarded(w, expectedVersion) == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        if (cmd.isDefault() && !wasDefault) {
            warehouses.clearOtherDefaults(cmd.sellerId(), w.operatorType, warehouseId, now);
        }
    }

    @Override
    @Transactional
    public void changeStatus(long sellerId, long warehouseId, String status, long operatorId) {
        if (status == null || !STATUSES.contains(status)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "status must be ACTIVE, SUSPENDED or CLOSED.");
        }
        WarehouseRow w = ofSeller(sellerId, warehouseId);
        if (status.equals(w.status)) {
            return;
        }
        if (Boolean.TRUE.equals(w.isDefault) && !WarehouseStatus.isActive(status)) {
            throw new BizException(InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED);
        }
        if (warehouses.changeStatus(w.id, w.version, status, now()) == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        boolean wasActive = WarehouseStatus.isActive(w.status);
        boolean nowActive = WarehouseStatus.isActive(status);
        if (wasActive != nowActive) {
            // offer 级有货只算启用仓（与 batchGetStock 同口径）：该仓有货的行若是 offer 唯一有货的启用仓，切换有货状态
            for (StockRow r : stocks.inStockRowsOf(warehouseId)) {
                if (stocks.countOtherInStock(r.offerId, r.id) == 0) {
                    events.publishEvent(new StockChanged(
                            DomainEvent.newEventId(),
                            String.valueOf(r.offerId),
                            clock.instant(),
                            r.offerId,
                            r.productId,
                            r.sellerId,
                            nowActive));
                }
            }
        }
    }

    @Override
    @Transactional
    public void replaceServiceAreas(long sellerId, long warehouseId, List<ServiceAreaDto> areas, long operatorId) {
        ofSeller(sellerId, warehouseId);
        Map<String, ServiceAreas.Area> unique = new LinkedHashMap<>();
        for (ServiceAreaDto a : areas == null ? List.<ServiceAreaDto>of() : areas) {
            ServiceAreas.Area n = ServiceAreas.normalize(a.areaType(), a.areaCode(), a.excluded());
            if (unique.put(n.type() + ":" + n.code(), n) != null) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Duplicate area: " + n.code());
            }
        }
        LocalDateTime now = now();
        sourcing.deleteAreas(warehouseId);
        for (ServiceAreas.Area a : unique.values()) {
            sourcing.insertArea(ids.nextId(), warehouseId, a.type().name(), a.code(), a.excluded(), now);
        }
    }

    @Override
    @Transactional
    public void replaceServiceCapabilities(
            long sellerId, long warehouseId, List<ServiceCapabilityDto> capabilities, long operatorId) {
        ofSeller(sellerId, warehouseId);
        Set<String> seen = new HashSet<>();
        List<ServiceCapabilityDto> list = capabilities == null ? List.of() : capabilities;
        for (ServiceCapabilityDto c : list) {
            if (c.serviceType() == null || !c.serviceType().matches("[A-Z][A-Z_]{1,23}")) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid serviceType.");
            }
            if (!seen.add(c.serviceType() + ":" + c.providerId())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Duplicate service capability.");
            }
            for (String p : c.zipPrefixes() == null ? List.<String>of() : c.zipPrefixes()) {
                if (p == null || !p.matches("\\d{1,5}")) {
                    throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid zip prefix: " + p);
                }
            }
        }
        LocalDateTime now = now();
        sourcing.deleteCapabilities(warehouseId);
        for (ServiceCapabilityDto c : list) {
            sourcing.insertCapability(
                    ids.nextId(),
                    warehouseId,
                    c.serviceType(),
                    c.providerId(),
                    JSON.writeValueAsString(c.zipPrefixes() == null ? List.of() : c.zipPrefixes()),
                    c.enabled(),
                    now);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceCapabilityDto> listServiceCapabilities(long sellerId, long warehouseId) {
        ofSeller(sellerId, warehouseId);
        return sourcing.capabilitiesOf(List.of(warehouseId)).stream()
                .map(c -> new ServiceCapabilityDto(
                        c.serviceType,
                        c.providerId == null ? 0 : c.providerId,
                        c.zipPrefixes == null
                                ? List.of()
                                : JSON.readValue(c.zipPrefixes, new TypeReference<List<String>>() {}),
                        Boolean.TRUE.equals(c.enabled)))
                .toList();
    }

    private WarehouseRow ofSeller(long sellerId, long warehouseId) {
        WarehouseRow w = warehouses.selectById(warehouseId);
        if (w == null || w.sellerId != sellerId || Boolean.TRUE.equals(w.deleted)) {
            throw new BizException(InventoryError.INV_WAREHOUSE_NOT_FOUND);
        }
        return w;
    }

    private WarehouseRow validated(SaveWarehouseCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "name is required.");
        }
        if (cmd.type() == null || !TYPES.contains(cmd.type())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid warehouse type.");
        }
        String operatorType = cmd.operatorType() == null ? "PLATFORM" : cmd.operatorType();
        if (!OPERATOR_TYPES.contains(operatorType)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "operatorType must be PLATFORM or SELLER.");
        }
        AddressDto a = cmd.address();
        if (a == null
                || blank(a.line1())
                || blank(a.city())
                || a.state() == null
                || !STATE.matcher(a.state().trim().toUpperCase(Locale.ROOT)).matches()
                || a.postalCode() == null
                || !ZIP.matcher(a.postalCode().trim()).matches()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "A valid US address is required.");
        }
        try {
            ZoneId.of(cmd.timezone());
        } catch (DateTimeException | NullPointerException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid timezone.");
        }
        if (cmd.cutoffTime() == null || cmd.handlingDays() < 0 || cmd.handlingDays() > 30) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "cutoffTime and handlingDays are required.");
        }
        Set<String> caps = new LinkedHashSet<>();
        for (String c : cmd.capabilities() == null ? Set.<String>of() : cmd.capabilities()) {
            if (!CAPABILITIES.contains(c)) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Unknown capability: " + c);
            }
            caps.add(c);
        }
        WarehouseRow w = new WarehouseRow();
        w.name = cmd.name().trim();
        w.type = cmd.type();
        w.operatorType = operatorType;
        w.country = a.country() == null || a.country().isBlank()
                ? "US"
                : a.country().trim().toUpperCase(Locale.ROOT);
        if (!"US".equals(w.country)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Only US warehouses are supported.");
        }
        w.state = a.state().trim().toUpperCase(Locale.ROOT);
        w.city = a.city().trim();
        w.postalCode = a.postalCode().trim().substring(0, 5);
        w.addressLine1 = a.line1().trim();
        w.addressLine2 = blank(a.line2()) ? null : a.line2().trim();
        w.timezone = cmd.timezone();
        w.cutoffTime = cmd.cutoffTime();
        w.handlingDays = cmd.handlingDays();
        w.capabilities = JSON.writeValueAsString(caps);
        w.priority = cmd.priority();
        return w;
    }

    private static String normalizeCode(String code) {
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(c).matches()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid warehouse code.");
        }
        return c;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static Set<String> capabilities(String json) {
        Set<String> result = new LinkedHashSet<>();
        if (json == null || json.isBlank()) {
            return result;
        }
        for (JsonNode n : JSON.readTree(json)) {
            result.add(n.asString());
        }
        return result;
    }

    // ---------------------------------------------------------------- 规则链

    @Override
    @Transactional(readOnly = true)
    public RuleChainView getRuleChain(long sellerId) {
        SourcingEngine.Settings s = engine.settings(sellerId);
        List<SourcingMapper.RuleRow> rows = sourcing.rules(sellerId);
        List<SourcingRuleView> rules = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (SourcingMapper.RuleRow r : rows) {
            rules.add(new SourcingRuleView(
                    r.ruleCode,
                    r.sortOrder == null ? 0 : r.sortOrder,
                    Boolean.TRUE.equals(r.enabled),
                    SourcingEngine.params(r.params)));
            present.add(r.ruleCode);
        }
        // 未配置的规则按默认顺序追加在末尾（停用），页面可一次看到全部规则
        int order = rules.size();
        for (SourcingRuleCode c : SourcingRuleCode.DEFAULT_ORDER) {
            if (!present.contains(c.name())) {
                rules.add(new SourcingRuleView(c.name(), ++order, rows.isEmpty(), Map.of()));
            }
        }
        return new RuleChainView(sellerId, rules, s.maxPackages(), s.allowSafetyStockFallback(), s.version());
    }

    @Override
    @Transactional
    public void saveRuleChain(SaveRuleChainCommand cmd) {
        List<RuleChainSourcing.RuleConfig> parsed = parseRules(cmd.rules());
        if (cmd.maxPackages() < 1 || cmd.maxPackages() > MAX_PACKAGES_LIMIT) {
            throw new BizException(InventoryError.INV_RULE_CHAIN_INVALID, "maxPackages must be between 1 and 3.");
        }
        LocalDateTime now = now();
        sourcing.insertSettingIfAbsent(cmd.sellerId(), now);
        if (sourcing.updateSetting(
                        cmd.sellerId(), cmd.maxPackages(), cmd.allowSafetyStockFallback(), cmd.expectedVersion(), now)
                == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        sourcing.deleteRules(cmd.sellerId());
        int order = 0;
        for (RuleChainSourcing.RuleConfig r : parsed) {
            sourcing.insertRule(
                    ids.nextId(),
                    cmd.sellerId(),
                    r.code().name(),
                    ++order,
                    r.enabled(),
                    r.params() == null || r.params().isEmpty() ? null : JSON.writeValueAsString(r.params()),
                    cmd.expectedVersion() + 1,
                    cmd.operatorId(),
                    now);
        }
    }

    /** 校验规则链并按 sortOrder 排序：规则码已知、不重复、参数合法。 */
    static List<RuleChainSourcing.RuleConfig> parseRules(List<SourcingRuleView> rules) {
        if (rules == null || rules.isEmpty()) {
            throw new BizException(InventoryError.INV_RULE_CHAIN_INVALID, "At least one rule is required.");
        }
        Set<SourcingRuleCode> seen = new HashSet<>();
        List<SourcingRuleView> sorted = new ArrayList<>(rules);
        sorted.sort((a, b) -> Integer.compare(a.sortOrder(), b.sortOrder()));
        List<RuleChainSourcing.RuleConfig> result = new ArrayList<>();
        for (SourcingRuleView r : sorted) {
            SourcingRuleCode code = SourcingRuleCode.parse(r.ruleCode());
            if (!seen.add(code)) {
                throw new BizException(InventoryError.INV_RULE_CHAIN_INVALID, "Duplicate rule: " + code);
            }
            Map<String, Object> params = r.params() == null ? Map.of() : r.params();
            if (code == SourcingRuleCode.NEAREST_ZONE && params.get("zoneTolerance") != null) {
                int t = toleranceOf(params.get("zoneTolerance"));
                if (t < 0 || t > 8) {
                    throw new BizException(InventoryError.INV_RULE_CHAIN_INVALID, "zoneTolerance must be 0–8.");
                }
            }
            result.add(new RuleChainSourcing.RuleConfig(code, r.enabled(), params));
        }
        return result;
    }

    private static int toleranceOf(Object v) {
        try {
            return v instanceof Number n
                    ? n.intValue()
                    : Integer.parseInt(v.toString().trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- 模拟

    @Override
    @Transactional(readOnly = true)
    public SimulationResult simulate(SimulateCommand cmd) {
        List<RuleChainSourcing.RuleConfig> rules =
                cmd.rulesOverride() == null || cmd.rulesOverride().isEmpty() ? null : parseRules(cmd.rulesOverride());
        if (cmd.historyDays() != null) {
            return simulateHistory(cmd.sellerId(), cmd.historyDays(), rules);
        }
        if (cmd.shipToZip() == null
                || !ZIP.matcher(cmd.shipToZip().trim()).matches()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "shipToZip and lines are required.");
        }
        cmd.lines().forEach(l -> StockOrderService.requireWholePositive(l.quantity()));
        SourcingEngine.Outcome out =
                orders.preview(cmd.sellerId(), cmd.shipToZip().trim(), cmd.lines(), rules);
        StockApi.PreviewSourcingResult preview = orders.previewResult(cmd.lines(), out);
        List<RuleDecisionView> trace = out.plan().trace().stream()
                .map(d -> new RuleDecisionView(d.ruleCode(), d.keptWarehouseIds(), d.reason()))
                .toList();
        return new SimulationResult(trace, preview.allocations(), null, null, 1);
    }

    private SimulationResult simulateHistory(long sellerId, int days, List<RuleChainSourcing.RuleConfig> rules) {
        if (days < 1 || days > 90) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "historyDays must be between 1 and 90.");
        }
        LocalDateTime to = now();
        LocalDateTime from = to.minusDays(days);
        int sample = 0;
        int splits = 0;
        BigDecimal zoneSum = BigDecimal.ZERO;
        int packages = 0;
        for (SourcingMapper.LogRow log : sourcing.logs(sellerId, null, from, to, HISTORY_SAMPLE_LIMIT, 0)) {
            JsonNode result = JSON.readTree(log.result);
            if (!"ORDER".equals(result.path("type").asString("ORDER"))) {
                continue; // 只重放订单选仓，不含补发与改派
            }
            Map<Long, BigDecimal> qtyByOffer = new LinkedHashMap<>();
            for (JsonNode a : result.path("allocations")) {
                if (LineItemType.GIFT.is(a.path("itemType").asString(LineItemType.GOODS.name()))) {
                    continue;
                }
                qtyByOffer.merge(
                        Long.parseLong(a.path("offerId").asString()),
                        new BigDecimal(a.path("quantity").asString()),
                        BigDecimal::add);
            }
            if (qtyByOffer.isEmpty() || log.shipToZip == null || log.shipToZip.isBlank()) {
                continue;
            }
            List<StockApi.PreviewLine> lines = new ArrayList<>();
            qtyByOffer.forEach((o, q) -> lines.add(new StockApi.PreviewLine(o, new Quantity(q), null)));
            SourcingEngine.Outcome out = orders.preview(sellerId, log.shipToZip, lines, rules);
            sample++;
            if (out.plan().split()) {
                splits++;
            }
            for (Long wh : out.plan().warehouseIds()) {
                zoneSum = zoneSum.add(BigDecimal.valueOf(out.zones().getOrDefault(wh, 9)));
                packages++;
            }
        }
        BigDecimal splitRate = sample == 0
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(splits).divide(BigDecimal.valueOf(sample), 4, RoundingMode.HALF_UP);
        BigDecimal avgZone =
                packages == 0 ? BigDecimal.ZERO : zoneSum.divide(BigDecimal.valueOf(packages), 2, RoundingMode.HALF_UP);
        return new SimulationResult(List.of(), List.of(), splitRate, avgZone, sample);
    }

    // ---------------------------------------------------------------- 选仓日志

    @Override
    @Transactional(readOnly = true)
    public PageResult<SourcingLogView> sourcingLogs(SourcingLogQuery q) {
        PageQuery page = q.page() == null ? new PageQuery(1, 20) : q.page();
        String bizNo =
                q.bizNo() == null || q.bizNo().isBlank() ? null : q.bizNo().trim();
        LocalDateTime from = utc(q.from());
        LocalDateTime to = utc(q.to());
        long total = sourcing.countLogs(q.sellerId(), bizNo, from, to);
        List<SourcingLogView> items = sourcing.logs(q.sellerId(), bizNo, from, to, page.size(), page.offset()).stream()
                .map(WarehouseAdminService::logView)
                .toList();
        return PageResult.of(items, total, page);
    }

    static SourcingLogView logView(SourcingMapper.LogRow r) {
        List<RuleDecisionView> trace = new ArrayList<>();
        for (JsonNode t : JSON.readTree(r.ruleTrace == null ? "[]" : r.ruleTrace)) {
            List<Long> kept = new ArrayList<>();
            for (JsonNode k : t.path("keptWarehouseIds")) {
                kept.add(Long.parseLong(k.asString()));
            }
            trace.add(new RuleDecisionView(
                    t.path("ruleCode").asString(), kept, t.path("reason").asString(null)));
        }
        return new SourcingLogView(
                r.bizNo,
                r.shipToZip,
                listOfMaps(r.candidates),
                listOfMaps(r.excluded),
                trace,
                r.result == null ? Map.of() : JSON.readValue(r.result, new TypeReference<Map<String, Object>>() {}),
                Boolean.TRUE.equals(r.split),
                Boolean.TRUE.equals(r.fallbackUsed),
                r.createdAt == null ? null : r.createdAt.toInstant(ZoneOffset.UTC));
    }

    private static List<Map<String, Object>> listOfMaps(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JSON.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
