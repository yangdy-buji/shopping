package com.yuanyuan.web.admin.inventory;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“仓库管理”（#6）与“选仓规则”（#7）：仓库主数据、配送区域、到仓提货服务能力、启停用；规则链顺序与参数、单笔 / 历史批量模拟、
 * 选仓日志；运营改派发货仓。权限点 inventory:warehouse（读接口也对 inventory:adjust 开放）；写操作与审计在同一事务。
 * 员工的商家视角固定 seller_id = 1；id 与数量以字符串收发。
 */
@Tag(name = "admin-warehouse")
@RestController
@RequestMapping("/api/admin/v1/inventory")
class WarehouseAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final WarehouseAdminApi warehouses;
    private final StockApi stock;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final OrderBizCodeQueryApi orderBizCodes;
    private final GeoRegionApi geo;
    private final OpsOrderApi orders;

    WarehouseAdminController(
            WarehouseAdminApi warehouses,
            StockApi stock,
            AuditApi audit,
            TransactionTemplate tx,
            OrderBizCodeQueryApi orderBizCodes,
            GeoRegionApi geo,
            OpsOrderApi orders) {
        this.warehouses = warehouses;
        this.stock = stock;
        this.audit = audit;
        this.tx = tx;
        this.orderBizCodes = orderBizCodes;
        this.geo = geo;
        this.orders = orders;
    }

    // ---------------------------------------------------------------- DTO

    record WarehouseServiceArea(
            @NotBlank String areaType, @NotBlank String areaCode, boolean excluded) {}

    record WarehouseServiceCapability(
            @NotBlank String serviceType, String providerId, List<String> zipPrefixes, boolean enabled) {}

    record WarehouseDetail(
            String warehouseId,
            String code,
            String name,
            String type,
            String operatorType,
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country,
            String timezone,
            String cutoffTime,
            int handlingDays,
            List<String> capabilities,
            List<WarehouseServiceArea> serviceAreas,
            List<WarehouseServiceCapability> serviceCapabilities,
            int priority,
            boolean isDefault,
            String status,
            int version,
            String district,
            String regionCode) {}

    /**
     * cutoffTime 为仓库当地时间 HH:mm；version 修改时必填。中国站（cn-#47）：regionCode 为区县级 6 位行政区划代码，省市区名称由服务端回填
     * （state、city 可不传），postalCode 选填；美国站 state 两位州代码、postalCode 必填。
     */
    record WarehouseSaveRequest(
            String code,
            @NotBlank String name,
            @NotBlank String type,
            String operatorType,
            @NotBlank String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            @NotBlank String timezone,
            @NotBlank String cutoffTime,
            Integer handlingDays,
            List<String> capabilities,
            Integer priority,
            Boolean isDefault,
            Integer version,
            String regionCode) {}

    record WarehouseCreated(String warehouseId) {}

    record WarehouseStatusRequest(@NotBlank String status) {}

    record WarehouseAreasRequest(@NotNull List<@Valid WarehouseServiceArea> areas) {}

    record WarehouseCapabilitiesRequest(@NotNull List<@Valid WarehouseServiceCapability> capabilities) {}

    /** params 为规则参数（如 NEAREST_ZONE 的 zoneTolerance）。 */
    record SourcingRuleItem(@NotBlank String ruleCode, int sortOrder, boolean enabled, Map<String, Object> params) {}

    record SourcingRuleChain(
            List<SourcingRuleItem> rules, int maxPackages, boolean allowSafetyStockFallback, int version) {}

    record SourcingRuleChainRequest(
            @NotNull List<@Valid SourcingRuleItem> rules,
            int maxPackages,
            boolean allowSafetyStockFallback,
            int version) {}

    record SourcingLineRequest(
            @NotBlank String offerId, @NotBlank String quantity, String parentOfferId) {}

    /** historyDays 非空为历史批量模拟（忽略 shipToZip / lines）；rules 非空时用它试算（不保存）。 */
    record SourcingSimulateRequest(
            String shipToZip,
            List<@Valid SourcingLineRequest> lines,
            Integer historyDays,
            List<@Valid SourcingRuleItem> rules) {}

    record SourcingDecision(String ruleCode, List<String> keptWarehouseIds, String reason) {}

    record SourcingAllocation(String offerId, String warehouseId, boolean deliverable) {}

    record SourcingSimulation(
            List<SourcingDecision> trace,
            List<SourcingAllocation> allocations,
            String splitRate,
            String avgZone,
            int sampleSize) {}

    record SourcingLogItem(
            String bizNo,
            String shipToZip,
            List<Map<String, Object>> candidates,
            List<Map<String, Object>> excluded,
            List<SourcingDecision> ruleTrace,
            Map<String, Object> result,
            boolean split,
            boolean fallbackUsed,
            Instant createdAt) {}

    /** requestId 为空时取请求头 Idempotency-Key；quantity 为空表示该行在原仓未出库的全部数量。 */
    record ReallocateRequest(
            String requestId,
            @NotBlank String orderNo,
            @NotBlank String itemId,
            @NotBlank String toWarehouseId,
            String quantity,
            String reason) {}

    record ReallocatedAllocation(
            String orderNo, String itemId, String offerId, String quantity, String warehouseId, String status) {}

    // ---------------------------------------------------------------- 仓库

    @Operation(summary = "仓库详情（含配送区域与到仓提货服务能力）")
    @RequirePermission({Permissions.INVENTORY_WAREHOUSE, Permissions.INVENTORY_ADJUST})
    @GetMapping("/warehouses/{warehouseId}")
    WarehouseDetail warehouse(@PathVariable String warehouseId) {
        long id = InventoryAdminController.id(warehouseId);
        WarehouseAdminApi.WarehouseView w = warehouses.listWarehouses(SELLER).stream()
                .filter(v -> v.id() == id)
                .findFirst()
                .orElseThrow(() -> new BizException(com.yuanyuan.inventory.api.InventoryError.INV_WAREHOUSE_NOT_FOUND));
        List<WarehouseServiceCapability> caps = warehouses.listServiceCapabilities(SELLER, id).stream()
                .map(c -> new WarehouseServiceCapability(
                        c.serviceType(), String.valueOf(c.providerId()), c.zipPrefixes(), c.enabled()))
                .toList();
        return new WarehouseDetail(
                String.valueOf(w.id()),
                w.code(),
                w.name(),
                w.type(),
                w.operatorType(),
                w.address().line1(),
                w.address().line2(),
                w.address().city(),
                w.address().state(),
                w.address().postalCode(),
                w.address().country(),
                w.timezone(),
                w.cutoffTime() == null ? null : w.cutoffTime().toString(),
                w.handlingDays(),
                List.copyOf(w.capabilities()),
                w.serviceAreas().stream()
                        .map(a -> new WarehouseServiceArea(a.areaType(), a.areaCode(), a.excluded()))
                        .toList(),
                caps,
                w.priority(),
                w.isDefault(),
                w.status(),
                w.version(),
                w.address().district(),
                w.address().regionCode());
    }

    @Operation(summary = "新建仓库（幂等键：编码）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PostMapping("/warehouses")
    WarehouseCreated createWarehouse(@Valid @RequestBody WarehouseSaveRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        SaveWarehouseCommand cmd = command(req, operator, address(req));
        long id = tx.execute(s -> {
            long created = warehouses.createWarehouse(cmd);
            record(http, operator, "inventory:warehouse:create", String.valueOf(created), Map.of("code", cmd.code()));
            return created;
        });
        return new WarehouseCreated(String.valueOf(id));
    }

    @Operation(summary = "修改仓库（version 乐观锁；编码不可改）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/warehouses/{warehouseId}")
    void updateWarehouse(
            @PathVariable String warehouseId, @Valid @RequestBody WarehouseSaveRequest req, HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        if (req.version() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.versionRequired"));
        }
        long operator = Auth.admin(http).accountId();
        SaveWarehouseCommand cmd = command(req, operator, address(req));
        tx.executeWithoutResult(s -> {
            warehouses.updateWarehouse(id, cmd, req.version());
            record(http, operator, "inventory:warehouse:update", warehouseId, Map.of("version", req.version()));
        });
    }

    @Operation(summary = "启用 / 暂停 / 关闭仓库（默认仓不可停用）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PostMapping("/warehouses/{warehouseId}/status")
    void changeStatus(
            @PathVariable String warehouseId, @Valid @RequestBody WarehouseStatusRequest req, HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            warehouses.changeStatus(SELLER, id, req.status(), operator);
            record(http, operator, "inventory:warehouse:status", warehouseId, Map.of("status", req.status()));
        });
    }

    @Operation(summary = "整体替换配送区域（STATE / ZIP3 / ZIP5，excluded 为排除）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/warehouses/{warehouseId}/service-areas")
    void replaceAreas(
            @PathVariable String warehouseId, @Valid @RequestBody WarehouseAreasRequest req, HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        long operator = Auth.admin(http).accountId();
        List<WarehouseAdminApi.ServiceAreaDto> areas = req.areas().stream()
                .map(a -> new WarehouseAdminApi.ServiceAreaDto(a.areaType(), a.areaCode(), a.excluded()))
                .toList();
        tx.executeWithoutResult(s -> {
            warehouses.replaceServiceAreas(SELLER, id, areas, operator);
            record(http, operator, "inventory:warehouse:service-areas", warehouseId, Map.of("count", areas.size()));
        });
    }

    @Operation(summary = "整体替换到仓提货服务能力")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/warehouses/{warehouseId}/service-capabilities")
    void replaceCapabilities(
            @PathVariable String warehouseId,
            @Valid @RequestBody WarehouseCapabilitiesRequest req,
            HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        long operator = Auth.admin(http).accountId();
        List<WarehouseAdminApi.ServiceCapabilityDto> caps = req.capabilities().stream()
                .map(c -> new WarehouseAdminApi.ServiceCapabilityDto(
                        c.serviceType(),
                        c.providerId() == null || c.providerId().isBlank()
                                ? 0L
                                : InventoryAdminController.id(c.providerId()),
                        c.zipPrefixes() == null ? List.of() : c.zipPrefixes(),
                        c.enabled()))
                .toList();
        tx.executeWithoutResult(s -> {
            warehouses.replaceServiceCapabilities(SELLER, id, caps, operator);
            record(
                    http,
                    operator,
                    "inventory:warehouse:service-capabilities",
                    warehouseId,
                    Map.of("count", caps.size()));
        });
    }

    /** 美国地址形状的保存命令（中国站之前的写法；截单时间等校验与 {@link #command(WarehouseSaveRequest, long, AddressDto)} 相同）。 */
    private static SaveWarehouseCommand command(WarehouseSaveRequest req, long operator) {
        return command(req, operator, usAddress(req));
    }

    private static SaveWarehouseCommand command(WarehouseSaveRequest req, long operator, AddressDto address) {
        LocalTime cutoff;
        try {
            cutoff = LocalTime.parse(req.cutoffTime().trim());
        } catch (DateTimeParseException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.cutoffTimeMustBeHHMm"));
        }
        return new SaveWarehouseCommand(
                SELLER,
                req.code(),
                req.name(),
                req.type(),
                req.operatorType(),
                address,
                req.timezone(),
                cutoff,
                req.handlingDays() == null ? 1 : req.handlingDays(),
                req.capabilities() == null ? java.util.Set.of() : new LinkedHashSet<>(req.capabilities()),
                req.priority() != null
                        ? req.priority()
                        : "SUPPLIER".equals(req.type()) ? WarehouseAdminApi.SUPPLIER_DEFAULT_PRIORITY : 100,
                Boolean.TRUE.equals(req.isDefault()),
                operator);
    }

    private static AddressDto usAddress(WarehouseSaveRequest req) {
        return new AddressDto(req.line1(), req.line2(), req.city(), req.state(), req.postalCode(), "US");
    }

    /** 美国站照旧；中国站按区划代码回填省市区（cn-#47），区划无效时交给库存模块按中国地址规则报错。 */
    private AddressDto address(WarehouseSaveRequest req) {
        if (!SiteContext.chinaSite()) {
            return usAddress(req);
        }
        ChinaRegions.Names names = ChinaRegions.resolve(geo, req.regionCode());
        return names == null
                ? new AddressDto(req.line1(), req.line2(), req.city(), req.state(), req.postalCode(), "CN", null, null)
                : new AddressDto(
                        req.line1(),
                        req.line2(),
                        names.city(),
                        names.province(),
                        req.postalCode(),
                        "CN",
                        names.district(),
                        req.regionCode().strip());
    }

    // ---------------------------------------------------------------- 规则链

    @Operation(summary = "选仓规则链与设置")
    @RequirePermission({Permissions.INVENTORY_WAREHOUSE, Permissions.INVENTORY_ADJUST})
    @GetMapping("/sourcing/rule-chain")
    SourcingRuleChain ruleChain() {
        WarehouseAdminApi.RuleChainView v = warehouses.getRuleChain(SELLER);
        return new SourcingRuleChain(
                v.rules().stream()
                        .map(r -> new SourcingRuleItem(r.ruleCode(), r.sortOrder(), r.enabled(), r.params()))
                        .toList(),
                v.maxPackages(),
                v.allowSafetyStockFallback(),
                v.version());
    }

    @Operation(summary = "发布选仓规则链（version 乐观锁；页面发布前二次确认）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/sourcing/rule-chain")
    void saveRuleChain(@Valid @RequestBody SourcingRuleChainRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        WarehouseAdminApi.SaveRuleChainCommand cmd = new WarehouseAdminApi.SaveRuleChainCommand(
                SELLER, rules(req.rules()), req.maxPackages(), req.allowSafetyStockFallback(), req.version(), operator);
        tx.executeWithoutResult(s -> {
            warehouses.saveRuleChain(cmd);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put(
                    "rules",
                    req.rules().stream()
                            .map(r -> r.ruleCode() + (r.enabled() ? "" : "(off)"))
                            .toList());
            detail.put("maxPackages", req.maxPackages());
            detail.put("allowSafetyStockFallback", req.allowSafetyStockFallback());
            record(http, operator, "inventory:sourcing:rule-chain", String.valueOf(SELLER), detail);
        });
    }

    @Operation(summary = "选仓模拟：单笔（邮编 + 商品）或历史批量（过去 N 天订单，按当前库存重放）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PostMapping("/sourcing/simulate")
    SourcingSimulation simulate(@Valid @RequestBody SourcingSimulateRequest req) {
        List<StockApi.PreviewLine> lines = new ArrayList<>();
        if (req.lines() != null) {
            for (SourcingLineRequest l : req.lines()) {
                lines.add(new StockApi.PreviewLine(
                        InventoryAdminController.id(l.offerId()),
                        quantity(l.quantity()),
                        InventoryAdminController.optionalId(l.parentOfferId())));
            }
        }
        WarehouseAdminApi.SimulationResult r = warehouses.simulate(new WarehouseAdminApi.SimulateCommand(
                SELLER,
                req.shipToZip(),
                lines,
                req.historyDays(),
                req.rules() == null || req.rules().isEmpty() ? null : rules(req.rules())));
        return new SourcingSimulation(
                r.trace().stream().map(WarehouseAdminController::decision).toList(),
                r.allocations().stream()
                        .map(a -> new SourcingAllocation(
                                String.valueOf(a.offerId()),
                                a.warehouseId() == null ? null : String.valueOf(a.warehouseId()),
                                a.deliverable()))
                        .toList(),
                plain(r.splitRate()),
                plain(r.avgZone()),
                r.sampleSize());
    }

    @Operation(summary = "选仓日志（为什么这单从这个仓发）")
    @RequirePermission({Permissions.INVENTORY_WAREHOUSE, Permissions.INVENTORY_ADJUST})
    @GetMapping("/sourcing/logs")
    PageResult<SourcingLogItem> sourcingLogs(
            @RequestParam(required = false) String bizNo,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return warehouses
                .sourcingLogs(
                        new WarehouseAdminApi.SourcingLogQuery(SELLER, bizNo, from, to, new PageQuery(page, size)))
                .map(l -> new SourcingLogItem(
                        l.bizNo(),
                        l.shipToZip(),
                        l.candidates(),
                        l.excluded(),
                        l.ruleTrace().stream()
                                .map(WarehouseAdminController::decision)
                                .toList(),
                        l.result(),
                        l.split(),
                        l.fallbackUsed(),
                        l.createdAt()));
    }

    // ---------------------------------------------------------------- 改派

    @Operation(summary = "运营改派发货仓（幂等键 requestId 或 Idempotency-Key）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PostMapping("/allocations/reallocate")
    ReallocatedAllocation reallocate(
            @Valid @RequestBody ReallocateRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        if (requestId == null || requestId.isBlank()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdRequired"));
        }
        // 自提单只能从买家选的门店出货（cn-#144）；按订单判断，发货单还没建好时也拦得住。查不到订单的交给库存按分配判断
        if (orderBizCodes.bizCodesByOrderNos(java.util.List.of(req.orderNo())).containsKey(req.orderNo())) {
            OrderDetailView order = orders.detail(req.orderNo());
            if (order.pickupStoreId() != null) {
                throw new BizException(
                        FulfillmentError.FUL_PICKUP_NOT_ALLOWED,
                        MessageText.variant(FulfillmentError.FUL_PICKUP_NOT_ALLOWED, "reallocate"));
            }
            // 即时配送同样只从下单时的门店发（cn-#170）：配送费与骑手取货点都按它定
            if (order.instant()) {
                throw new BizException(
                        FulfillmentError.FUL_INSTANT_NOT_ALLOWED,
                        MessageText.variant(FulfillmentError.FUL_INSTANT_NOT_ALLOWED, "reallocate"));
            }
        }
        long operator = Auth.admin(http).accountId();
        StockApi.ReallocateCommand cmd = new StockApi.ReallocateCommand(
                requestId,
                req.orderNo(),
                InventoryAdminController.id(req.itemId()),
                InventoryAdminController.id(req.toWarehouseId()),
                req.quantity() == null || req.quantity().isBlank() ? null : quantity(req.quantity()),
                req.reason(),
                operator,
                // 子单业务身份由调用方带入（库存不依赖交易），写入 AllocationReallocated（平台 SPI A9，platform-spi #71）
                orderBizCodes.bizCodesByOrderNos(List.of(req.orderNo())).getOrDefault(req.orderNo(), BizCoded.NONE));
        StockApi.AllocationView v = tx.execute(s -> {
            StockApi.AllocationView view = stock.reallocate(cmd);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("itemId", req.itemId());
            detail.put("toWarehouseId", req.toWarehouseId());
            record(http, operator, "inventory:allocation:reallocate", req.orderNo(), detail);
            return view;
        });
        return new ReallocatedAllocation(
                v.orderNo(),
                String.valueOf(v.itemId()),
                String.valueOf(v.offerId()),
                v.quantity().toString(),
                v.warehouse() == null ? null : String.valueOf(v.warehouse().id()),
                v.status());
    }

    // ---------------------------------------------------------------- 内部

    private static List<WarehouseAdminApi.SourcingRuleView> rules(List<SourcingRuleItem> items) {
        return items.stream()
                .map(r -> new WarehouseAdminApi.SourcingRuleView(
                        r.ruleCode(), r.sortOrder(), r.enabled(), r.params() == null ? Map.of() : r.params()))
                .toList();
    }

    private static SourcingDecision decision(WarehouseAdminApi.RuleDecisionView d) {
        return new SourcingDecision(
                d.ruleCode(), d.keptWarehouseIds().stream().map(String::valueOf).toList(), d.reason());
    }

    private static Quantity quantity(String s) {
        BigDecimal v = InventoryAdminController.decimal(s);
        return new Quantity(v);
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private void record(
            HttpServletRequest http, long operator, String action, String targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                SELLER,
                action,
                action.startsWith("inventory:sourcing")
                        ? "SOURCING_RULE_CHAIN"
                        : action.startsWith("inventory:allocation") ? "ORDER" : "WAREHOUSE",
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
