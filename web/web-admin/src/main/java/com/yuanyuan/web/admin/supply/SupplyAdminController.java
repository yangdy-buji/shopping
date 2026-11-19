package com.yuanyuan.web.admin.supply;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplierAdminApi.ConnectionView;
import com.yuanyuan.supply.api.SupplierAdminApi.SaveConnectionCommand;
import com.yuanyuan.supply.api.SupplierAdminApi.SaveSupplierCommand;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链基础数据的最小后台接口（平台 SPI 计划 S4，变更 platform-spi #350–#369）：供应商、连接、货源登记、SKU 绑定。只包装 supply 的现有 api，
 * 让人工供应商在 S8 的管理页面之前就能在后台接入（dev 演示经这些接口建数据）；S8 在同一路径上扩展（改、停用、目录搜索、候选审核、页面），
 * 并可把维护类操作拆成单独的权限点。权限暂用 supply:operate；写操作带 Idempotency-Key 并写审计。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply")
class SupplyAdminController {

    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private final SupplierAdminApi suppliers;
    private final SourceCatalogApi catalog;
    private final BindingApi bindings;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    SupplyAdminController(
            SupplierAdminApi suppliers,
            SourceCatalogApi catalog,
            BindingApi bindings,
            AuditApi audit,
            AdminIdempotency idempotency) {
        this.suppliers = suppliers;
        this.catalog = catalog;
        this.bindings = bindings;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    // ---------------------------------------------------------------- DTO（64 位 id 以字符串返回）

    record SupSupplierRequest(
            String code,
            String name,
            String providerCode,
            Set<String> fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            String warehouseId,
            int slaDays) {}

    record SupSupplierResponse(
            String supplierId,
            String code,
            String name,
            String providerCode,
            Set<String> fulfillmentModes,
            String paymentMode,
            String warehouseId,
            int slaDays,
            String status,
            int version) {
        static SupSupplierResponse of(SupplierView v) {
            return new SupSupplierResponse(
                    String.valueOf(v.supplierId()),
                    v.code(),
                    v.name(),
                    v.providerCode(),
                    v.fulfillmentModes(),
                    v.paymentMode(),
                    v.warehouseId() == null ? null : String.valueOf(v.warehouseId()),
                    v.slaDays(),
                    v.status(),
                    v.version());
        }
    }

    /** @param connectionId 部署配置 shop.biz.connections 里登记的连接 id（如人工供应商的 manual-main） */
    record SupConnectionRequest(String connectionId, String credentialRef, String webhookSecretRef) {}

    record SupConnectionResponse(
            String id,
            String supplierId,
            String connectionId,
            String providerCode,
            String environment,
            String status,
            String healthStatus,
            String lastError) {
        static SupConnectionResponse of(ConnectionView v) {
            return new SupConnectionResponse(
                    String.valueOf(v.id()),
                    String.valueOf(v.supplierId()),
                    v.connectionId(),
                    v.providerCode(),
                    v.environment(),
                    v.status(),
                    v.healthStatus(),
                    v.lastError());
        }
    }

    record SupVariantRequest(String extVariantId, String extSku, Map<String, String> options, String cost) {}

    record SupSourceProductRequest(
            String supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            List<SupVariantRequest> variants) {}

    record SupVariantResponse(String sourceVariantId, String extVariantId, String extSku, String cost, String status) {}

    record SupSourceProductResponse(
            String sourceProductId,
            String supplierId,
            String extProductId,
            String title,
            String status,
            String curationStatus,
            List<SupVariantResponse> variants) {
        static SupSourceProductResponse of(SourceProductView v) {
            return new SupSourceProductResponse(
                    String.valueOf(v.sourceProductId()),
                    String.valueOf(v.supplierId()),
                    v.extProductId(),
                    v.title(),
                    v.status(),
                    v.curationStatus(),
                    v.variants().stream()
                            .map(x -> new SupVariantResponse(
                                    String.valueOf(x.sourceVariantId()),
                                    x.extVariantId(),
                                    x.extSku(),
                                    x.cost() == null ? null : x.cost().toPlainString(),
                                    x.status()))
                            .toList());
        }
    }

    /** @param stockCap 同步到虚拟仓的可售上限，可空 */
    record SupBindingRequest(
            String offerId,
            String productId,
            String supplierId,
            String sourceVariantId,
            int packQty,
            int priority,
            String warehouseId,
            String stockCap) {}

    record SupBindingResponse(
            String bindingId,
            String offerId,
            String supplierId,
            String sourceVariantId,
            String extVariantId,
            int packQty,
            int priority,
            String warehouseId,
            boolean active) {
        static SupBindingResponse of(BindingView v) {
            return new SupBindingResponse(
                    String.valueOf(v.bindingId()),
                    String.valueOf(v.offerId()),
                    String.valueOf(v.supplierId()),
                    String.valueOf(v.sourceVariantId()),
                    v.extVariantId(),
                    v.packQty(),
                    v.priority(),
                    String.valueOf(v.warehouseId()),
                    v.active());
        }
    }

    // ---------------------------------------------------------------- 供应商与连接

    @Operation(operationId = "supplySuppliers", summary = "供应商列表")
    @GetMapping("/suppliers")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<SupSupplierResponse> suppliers() {
        return suppliers.listSuppliers().stream().map(SupSupplierResponse::of).toList();
    }

    @Operation(operationId = "supplyCreateSupplier", summary = "新建供应商（提供方 code 如 manual；虚拟仓须为 SUPPLIER 类型）")
    @PostMapping("/suppliers")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupSupplierResponse createSupplier(
            @RequestBody SupSupplierRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return write(
                http, p, "supply:supplier:create", "SUPPLIER", idempotencyKey, req, SupSupplierResponse.class, () -> {
                    long id = suppliers.createSupplier(new SaveSupplierCommand(
                            req.code(),
                            req.name(),
                            req.providerCode(),
                            req.fulfillmentModes(),
                            req.paymentMode(),
                            req.defaultShipFrom(),
                            req.warehouseId() == null ? null : id(req.warehouseId()),
                            req.slaDays(),
                            null,
                            p.accountId()));
                    return SupSupplierResponse.of(suppliers.getSupplier(id));
                });
    }

    @Operation(operationId = "supplyConnections", summary = "供应商的连接")
    @GetMapping("/suppliers/{supplierId}/connections")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<SupConnectionResponse> connections(@PathVariable String supplierId) {
        return suppliers.listConnections(id(supplierId)).stream()
                .map(SupConnectionResponse::of)
                .toList();
    }

    @Operation(
            operationId = "supplyCreateConnection",
            summary = "登记连接（连接 id 须已在部署配置 shop.biz.connections 登记且提供方与供应商一致，否则 SUP_CONNECTION_NOT_REGISTERED）")
    @PostMapping("/suppliers/{supplierId}/connections")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupConnectionResponse createConnection(
            @PathVariable String supplierId,
            @RequestBody SupConnectionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        return write(
                http,
                p,
                "supply:connection:create",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupConnectionResponse.class,
                () -> {
                    long rowId = suppliers.createConnection(new SaveConnectionCommand(
                            sid,
                            req.connectionId(),
                            req.credentialRef(),
                            req.webhookSecretRef(),
                            Map.of(),
                            null,
                            null,
                            p.accountId()));
                    return suppliers.listConnections(sid).stream()
                            .filter(c -> c.id() == rowId)
                            .findFirst()
                            .map(SupConnectionResponse::of)
                            .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
                });
    }

    // ---------------------------------------------------------------- 货源与绑定

    @Operation(operationId = "supplySourceProducts", summary = "已登记的货源商品")
    @GetMapping("/source-products")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<SupSourceProductResponse> sourceProducts(
            @RequestParam(required = false) String supplierId, @RequestParam(defaultValue = "50") int limit) {
        return catalog
                .listProducts(supplierId == null ? null : id(supplierId), null, Math.min(Math.max(limit, 1), 200))
                .stream()
                .map(SupSourceProductResponse::of)
                .toList();
    }

    @Operation(operationId = "supplyImportSourceProduct", summary = "登记货源商品（不经目录端口，按供应商 + 外部商品 id 幂等；人工供应商用它录入货源与成本）")
    @PostMapping("/source-products")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupSourceProductResponse importSourceProduct(
            @RequestBody SupSourceProductRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        List<VariantInput> variants = req.variants() == null
                ? List.of()
                : req.variants().stream()
                        .map(v -> new VariantInput(
                                v.extVariantId(),
                                v.extSku(),
                                v.options() == null ? Map.of() : v.options(),
                                null,
                                null,
                                null,
                                money(v.cost())))
                        .toList();
        return write(
                http,
                p,
                "supply:source-product:import",
                "SOURCE_PRODUCT",
                idempotencyKey,
                req,
                SupSourceProductResponse.class,
                () -> SupSourceProductResponse.of(catalog.importProduct(new ImportSourceProductCommand(
                        id(req.supplierId()),
                        req.extProductId(),
                        req.title(),
                        req.extCategoryId(),
                        Map.of(),
                        variants,
                        p.accountId()))));
    }

    @Operation(operationId = "supplyBindings", summary = "商品（offer）的货源绑定")
    @GetMapping("/bindings")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<SupBindingResponse> bindings(@RequestParam String offerId) {
        return bindings.listByOffer(id(offerId)).stream()
                .map(SupBindingResponse::of)
                .toList();
    }

    @Operation(operationId = "supplyBind", summary = "绑定商品与货源变体（虚拟仓须为供应商登记的虚拟仓）")
    @PostMapping("/bindings")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupBindingResponse bind(
            @RequestBody SupBindingRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        BigDecimal cap = req.stockCap() == null || req.stockCap().isBlank() ? null : decimal(req.stockCap());
        return write(
                http,
                p,
                "supply:binding:create",
                "BINDING",
                idempotencyKey,
                req,
                SupBindingResponse.class,
                () -> SupBindingResponse.of(bindings.bind(new BindCommand(
                        id(req.offerId()),
                        id(req.productId()),
                        id(req.supplierId()),
                        id(req.sourceVariantId()),
                        req.packQty() <= 0 ? 1 : req.packQty(),
                        req.priority(),
                        id(req.warehouseId()),
                        cap,
                        p.accountId()))));
    }

    // ---------------------------------------------------------------- 工具

    private <T> T write(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String targetType,
            String idempotencyKey,
            Object body,
            Class<T> type,
            Supplier<T> call) {
        return idempotency.run("admin:" + p.accountId(), "supply.admin." + action, idempotencyKey, body, type, () -> {
            T result = call.get();
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    p.accountId(),
                    1L,
                    action,
                    targetType,
                    targetOf(result),
                    Map.of(),
                    null,
                    http.getRemoteAddr()));
            return result;
        });
    }

    private static String targetOf(Object result) {
        return switch (result) {
            case SupSupplierResponse s -> s.supplierId();
            case SupConnectionResponse c -> c.connectionId();
            case SupSourceProductResponse s -> s.sourceProductId();
            case SupBindingResponse b -> b.bindingId();
            default -> "";
        };
    }

    private static Money money(String amount) {
        if (amount == null || amount.isBlank()) {
            return null;
        }
        if (!AMOUNT.matcher(amount.trim()).matches()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return Money.usd(new BigDecimal(amount.trim()));
    }

    private static BigDecimal decimal(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }
}
