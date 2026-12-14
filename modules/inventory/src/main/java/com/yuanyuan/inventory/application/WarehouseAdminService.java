package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.ServiceAreas;
import com.yuanyuan.inventory.domain.SourcingRuleCode;
import com.yuanyuan.inventory.domain.WarehouseStatus;
import com.yuanyuan.inventory.domain.WarehouseType;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.time.Clock;
import java.time.DateTimeException;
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
class WarehouseAdminService implements WarehouseAdminApi, com.yuanyuan.inventory.api.SourcingSiteApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final Set<String> TYPES =
            Arrays.stream(WarehouseType.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());
    /** 供应商虚拟仓功能开关（供应链 S1）：关闭时不能建 SUPPLIER 仓，也不能同步可售数。 */
    static final String SUPPLIER_FLAG = "inventory.supplier-warehouse";

    static final Set<String> OPERATOR_TYPES = Set.of("PLATFORM", "SELLER");
    static final Set<String> STATUSES =
            Arrays.stream(WarehouseStatus.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());
    static final Set<String> CAPABILITIES = Set.of("FOOD", "HAZMAT", "OVERSIZE", "TEMPERATURE_CONTROLLED");
    static final int MAX_PACKAGES_LIMIT = 3;

    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{1,31}");
    private static final Pattern STATE = Pattern.compile("[A-Z]{2}");
    static final Pattern ZIP = Pattern.compile("\\d{5}(-\\d{4})?");
    /** 省级行政区划代码前两位（11 北京 … 65 新疆；71 台湾、81 香港、82 澳门）。 */
    private static final Pattern PROVINCE = Pattern.compile("[1-8]\\d");

    private static final int MAX_TRANSIT_DAYS = 30;

    private static final Pattern CN_REGION = Pattern.compile("\\d{6}");
    private static final Pattern CN_POSTCODE = Pattern.compile("\\d{6}");

    private final WarehouseMapper warehouses;
    private final SourcingMapper sourcing;
    private final SourcingEngine engine;
    private final SourcingSimulator simulator;
    private final StockMapper stocks;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;
    private final FeatureFlags flags;

    WarehouseAdminService(
            WarehouseMapper warehouses,
            SourcingMapper sourcing,
            SourcingEngine engine,
            SourcingSimulator simulator,
            StockMapper stocks,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock,
            FeatureFlags flags) {
        this.flags = flags;
        this.stocks = stocks;
        this.events = events;
        this.warehouses = warehouses;
        this.sourcing = sourcing;
        this.engine = engine;
        this.simulator = simulator;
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
                new AddressDto(
                        w.addressLine1,
                        w.addressLine2,
                        w.city,
                        w.state,
                        w.postalCode,
                        w.country,
                        w.district,
                        w.regionCode),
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
        boolean supplier = WarehouseType.isSupplier(w.type);
        if (supplier) {
            // 供应商虚拟仓（供应链 S1）：受开关控制；不能是默认仓（默认仓用于 OfferChanged 建 0 库存行，虚拟仓的行只经同步建）
            if (!flags.isOn(SUPPLIER_FLAG)) {
                throw new BizException(InventoryError.INV_SUPPLIER_WAREHOUSE_DISABLED);
            }
            if (cmd.isDefault()) {
                throw supplierNotDefault();
            }
        }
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
        boolean makeDefault =
                !supplier && (cmd.isDefault() || warehouses.countDefaults(cmd.sellerId(), w.operatorType) == 0);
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.warehouseCodeImmutable"));
        }
        WarehouseRow w = validated(cmd);
        if (WarehouseType.isSupplier(current.type) != WarehouseType.isSupplier(w.type)) {
            // 虚拟仓与实体仓的库存口径不同（同步写入、不记库存价值），不能互相改类型
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "inventory.supplierWarehouseTypeImmutable"));
        }
        if (WarehouseType.isSupplier(w.type) && cmd.isDefault()) {
            throw supplierNotDefault();
        }
        boolean wasDefault = Boolean.TRUE.equals(current.isDefault);
        if (wasDefault && (!cmd.isDefault() || !Objects.equals(current.operatorType, w.operatorType))) {
            // 不能直接取消默认或把默认仓改成另一种运营方：先把另一个仓设为默认
            throw new BizException(InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED);
        }
        if (cmd.isDefault() && !WarehouseStatus.isActive(current.status)) {
            throw new BizException(
                    InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED,
                    MessageText.variant(InventoryError.INV_WAREHOUSE_DEFAULT_REQUIRED, "inactive"));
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.warehouseStatus"));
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
                            nowActive,
                            BizCoded.NONE));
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
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.duplicateArea", n.code()));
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
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.serviceType"));
            }
            if (!seen.add(c.serviceType() + ":" + c.providerId())) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.duplicateCapability"));
            }
            for (String p : c.zipPrefixes() == null ? List.<String>of() : c.zipPrefixes()) {
                if (p == null || !p.matches("\\d{1,5}")) {
                    throw new BizException(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            MessageText.variant(
                                    CommonError.COMMON_INVALID_ARGUMENT, "inventory.zipPrefix", String.valueOf(p)));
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

    @Override
    @Transactional(readOnly = true)
    public List<WarehouseAdminApi.ProvinceTransitDto> listProvinceTransit(long sellerId, long warehouseId) {
        ofSeller(sellerId, warehouseId);
        return sourcing.provinceTransitOf(warehouseId).stream()
                .map(r -> new WarehouseAdminApi.ProvinceTransitDto(
                        r.provinceCode, r.transitDays == null ? 0 : r.transitDays))
                .toList();
    }

    @Override
    @Transactional
    public void replaceProvinceTransit(
            long sellerId, long warehouseId, List<WarehouseAdminApi.ProvinceTransitDto> rows, long operatorId) {
        ofSeller(sellerId, warehouseId);
        Map<String, Integer> unique = new LinkedHashMap<>();
        for (WarehouseAdminApi.ProvinceTransitDto r :
                rows == null ? List.<WarehouseAdminApi.ProvinceTransitDto>of() : rows) {
            String code = r.provinceCode() == null ? "" : r.provinceCode().trim();
            if (!PROVINCE.matcher(code).matches()) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.provinceCode", code));
            }
            if (r.transitDays() < 1 || r.transitDays() > MAX_TRANSIT_DAYS) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.transitDays", code));
            }
            if (unique.put(code, r.transitDays()) != null) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.duplicateArea", code));
            }
        }
        LocalDateTime now = now();
        sourcing.deleteProvinceTransit(warehouseId);
        unique.forEach((code, days) -> sourcing.insertProvinceTransit(warehouseId, code, days, operatorId, now));
    }

    private WarehouseRow ofSeller(long sellerId, long warehouseId) {
        WarehouseRow w = warehouses.selectById(warehouseId);
        if (w == null || w.sellerId != sellerId || Boolean.TRUE.equals(w.deleted)) {
            throw new BizException(InventoryError.INV_WAREHOUSE_NOT_FOUND);
        }
        return w;
    }

    /**
     * 校验保存仓库的请求并转成行（不落库）：名称、仓类型、运营方（供应商虚拟仓只能由平台运营）、国家须为本站点国家、地址
     * （中国站要省市区与区划码，美国站要州与 5 位邮编）、时区、截单时间与备货天数（0–30）、仓能力枚举。不通过时抛参数错误并带具体原因。
     */
    private WarehouseRow validated(SaveWarehouseCommand cmd) {
        String operatorType = validatedOperatorType(cmd);
        AddressDto a = cmd.address();
        String country = validatedCountry(a);
        boolean china = "CN".equals(country);
        if (a == null || blank(a.line1()) || blank(a.city()) || (china ? !chinaAddress(a) : !usAddress(a))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            china ? "inventory.warehouseAddressCn" : "inventory.warehouseAddress"));
        }
        validateSchedule(cmd);
        Set<String> caps = validatedCapabilities(cmd);
        return toRow(cmd, operatorType, country, china, caps);
    }

    /** 校验名称与仓类型，取运营方（缺省 PLATFORM）并校验；供应商虚拟仓只能由平台运营。 */
    private String validatedOperatorType(SaveWarehouseCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.warehouseNameRequired"));
        }
        if (cmd.type() == null || !TYPES.contains(cmd.type())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.warehouseType"));
        }
        String operatorType = cmd.operatorType() == null ? "PLATFORM" : cmd.operatorType();
        if (!OPERATOR_TYPES.contains(operatorType)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.operatorType"));
        }
        if (WarehouseType.isSupplier(cmd.type()) && !"PLATFORM".equals(operatorType)) {
            // 直发仍由平台对买家承诺配送（评审页 B5）
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.supplierWarehouseOperator"));
        }
        return operatorType;
    }

    /** 取仓库国家（未填按本站点国家，大写），须为本站点国家。 */
    private String validatedCountry(AddressDto a) {
        String country = a == null || a.country() == null || a.country().isBlank()
                ? SiteContext.country()
                : a.country().trim().toUpperCase(Locale.ROOT);
        if (!SiteContext.country().equals(country)) {
            // 仓库在本站点所在国家（美国站 US、中国站 CN）
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            SiteContext.chinaSite() ? "inventory.warehouseCountryCn" : "inventory.warehouseCountry"));
        }
        return country;
    }

    /** 校验时区可解析、截单时间必填、备货天数 0–30。 */
    private void validateSchedule(SaveWarehouseCommand cmd) {
        try {
            ZoneId.of(cmd.timezone());
        } catch (DateTimeException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.timezone"));
        }
        if (cmd.cutoffTime() == null || cmd.handlingDays() < 0 || cmd.handlingDays() > 30) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.cutoffRequired"));
        }
    }

    /** 校验仓能力都是已知枚举，按原顺序去重。 */
    private Set<String> validatedCapabilities(SaveWarehouseCommand cmd) {
        Set<String> caps = new LinkedHashSet<>();
        for (String c : cmd.capabilities() == null ? Set.<String>of() : cmd.capabilities()) {
            if (!CAPABILITIES.contains(c)) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(
                                CommonError.COMMON_INVALID_ARGUMENT, "inventory.unknownCapability", String.valueOf(c)));
            }
            caps.add(c);
        }
        return caps;
    }

    /** 把校验过的请求转成仓库行：中国站写省市区与区划码、邮编选填，美国站州大写、邮编取前 5 位。 */
    private WarehouseRow toRow(
            SaveWarehouseCommand cmd, String operatorType, String country, boolean china, Set<String> caps) {
        AddressDto a = cmd.address();
        WarehouseRow w = new WarehouseRow();
        w.name = cmd.name().trim();
        w.type = cmd.type();
        w.operatorType = operatorType;
        w.country = country;
        w.city = a.city().trim();
        if (china) {
            w.state = a.state().trim();
            w.district = a.district().trim();
            w.regionCode = a.regionCode().trim();
            w.postalCode = blank(a.postalCode()) ? "" : a.postalCode().trim();
        } else {
            w.state = a.state().trim().toUpperCase(Locale.ROOT);
            w.postalCode = a.postalCode().trim().substring(0, 5);
        }
        w.addressLine1 = a.line1().trim();
        w.addressLine2 = blank(a.line2()) ? null : a.line2().trim();
        w.timezone = cmd.timezone();
        w.cutoffTime = cmd.cutoffTime();
        w.handlingDays = cmd.handlingDays();
        w.capabilities = JSON.writeValueAsString(caps);
        w.priority = cmd.priority();
        return w;
    }

    private static boolean usAddress(AddressDto a) {
        return a.state() != null
                && STATE.matcher(a.state().trim().toUpperCase(Locale.ROOT)).matches()
                && a.postalCode() != null
                && ZIP.matcher(a.postalCode().trim()).matches();
    }

    /** 中国地址：省市区齐全、区划代码 6 位，邮编选填（填了须 6 位数字）。 */
    private static boolean chinaAddress(AddressDto a) {
        return !blank(a.state())
                && a.state().trim().length() <= 32
                && !blank(a.district())
                && a.regionCode() != null
                && CN_REGION.matcher(a.regionCode().trim()).matches()
                && (blank(a.postalCode())
                        || CN_POSTCODE.matcher(a.postalCode().trim()).matches());
    }

    private static BizException supplierNotDefault() {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.supplierWarehouseNotDefault"));
    }

    private static String normalizeCode(String code) {
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(c).matches()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.warehouseCode"));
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
        for (SourcingRuleCode c : SourcingRuleCode.defaultOrder()) {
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
            throw new BizException(
                    InventoryError.INV_RULE_CHAIN_INVALID,
                    MessageText.variant(InventoryError.INV_RULE_CHAIN_INVALID, "maxPackages"));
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

    @Override
    @Transactional
    public List<com.yuanyuan.inventory.api.SourcingSiteApi.RuleChange> alignToCountry(String country, long sellerId) {
        if (!"CN".equals(country)) {
            return List.of();
        }
        List<SourcingMapper.RuleRow> rows = sourcing.rules(sellerId);
        String province = SourcingRuleCode.NEAREST_PROVINCE.name();
        if (rows.isEmpty() || rows.stream().anyMatch(r -> province.equals(r.ruleCode))) {
            return List.of();
        }
        int at = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (SourcingRuleCode.WHOLE_ORDER.name().equals(rows.get(i).ruleCode)) {
                at = i + 1;
            }
        }
        SourcingMapper.RuleRow added = new SourcingMapper.RuleRow();
        added.ruleCode = province;
        added.enabled = true;
        List<SourcingMapper.RuleRow> ordered = new ArrayList<>(rows);
        ordered.add(at, added);
        int version = engine.settings(sellerId).version();
        LocalDateTime now = now();
        sourcing.deleteRules(sellerId);
        int order = 0;
        for (SourcingMapper.RuleRow r : ordered) {
            sourcing.insertRule(
                    ids.nextId(),
                    sellerId,
                    r.ruleCode,
                    ++order,
                    Boolean.TRUE.equals(r.enabled),
                    r.params == null || r.params.isBlank() || "null".equals(r.params) ? null : r.params,
                    version,
                    0,
                    now);
        }
        return List.of(new com.yuanyuan.inventory.api.SourcingSiteApi.RuleChange(sellerId, province, at + 1, true));
    }

    /** 校验规则链并按 sortOrder 排序：规则码已知、不重复、参数合法。 */
    static List<RuleChainSourcing.RuleConfig> parseRules(List<SourcingRuleView> rules) {
        if (rules == null || rules.isEmpty()) {
            throw new BizException(
                    InventoryError.INV_RULE_CHAIN_INVALID,
                    MessageText.variant(InventoryError.INV_RULE_CHAIN_INVALID, "rulesRequired"));
        }
        Set<SourcingRuleCode> seen = new HashSet<>();
        List<SourcingRuleView> sorted = new ArrayList<>(rules);
        sorted.sort((a, b) -> Integer.compare(a.sortOrder(), b.sortOrder()));
        List<RuleChainSourcing.RuleConfig> result = new ArrayList<>();
        for (SourcingRuleView r : sorted) {
            SourcingRuleCode code = SourcingRuleCode.parse(r.ruleCode());
            if (!seen.add(code)) {
                throw new BizException(
                        InventoryError.INV_RULE_CHAIN_INVALID,
                        MessageText.variant(
                                InventoryError.INV_RULE_CHAIN_INVALID, "duplicateRule", String.valueOf(code)));
            }
            Map<String, Object> params = r.params() == null ? Map.of() : r.params();
            if (code == SourcingRuleCode.NEAREST_ZONE && params.get("zoneTolerance") != null) {
                int t = toleranceOf(params.get("zoneTolerance"));
                if (t < 0 || t > 8) {
                    throw new BizException(
                            InventoryError.INV_RULE_CHAIN_INVALID,
                            MessageText.variant(InventoryError.INV_RULE_CHAIN_INVALID, "zoneTolerance"));
                }
            }
            if (code == SourcingRuleCode.NEAREST_PROVINCE && params.get("dayTolerance") != null) {
                int t = toleranceOf(params.get("dayTolerance"));
                if (t < 0 || t > 10) {
                    throw new BizException(
                            InventoryError.INV_RULE_CHAIN_INVALID,
                            MessageText.variant(InventoryError.INV_RULE_CHAIN_INVALID, "dayTolerance"));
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

    // ---------------------------------------------------------------- 模拟与选仓日志（实现见 SourcingSimulator）

    @Override
    @Transactional(readOnly = true)
    public SimulationResult simulate(SimulateCommand cmd) {
        return simulator.simulate(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<SourcingLogView> sourcingLogs(SourcingLogQuery q) {
        return simulator.sourcingLogs(q);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
