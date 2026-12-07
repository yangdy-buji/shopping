package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.optionalId;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.str;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplierAdminApi.ConnectionView;
import com.yuanyuan.supply.api.SupplierAdminApi.SaveConnectionCommand;
import com.yuanyuan.supply.api.SupplierAdminApi.SaveSupplierCommand;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import com.yuanyuan.supply.api.SupplierAdminApi.UpdateConnectionCommand;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：供应商与连接（平台 SPI 计划 S4 的最小接口 + S8 的修改、启停、一键建虚拟仓，变更 platform-spi #358、#390–#391）。
 * 读 supply:read（持 supply:manage / supply:operate 也可读）；写 supply:manage。连接只收凭证与 Webhook 密钥的引用名（Secrets Manager 名），
 * 不接收也不返回明文密钥；连接 id 须是部署配置 shop.biz.connections 里登记、且未被别的供应商占用的连接（下拉见 available-connections）。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply")
class SupplierAdminController {

    private final SupplierAdminApi suppliers;
    private final WarehouseAdminApi warehouses;
    private final SupplyAdminSupport support;

    SupplierAdminController(SupplierAdminApi suppliers, WarehouseAdminApi warehouses, SupplyAdminSupport support) {
        this.suppliers = suppliers;
        this.warehouses = warehouses;
        this.support = support;
    }

    // ---------------------------------------------------------------- DTO（64 位 id 以字符串返回）

    /**
     * @param virtualWarehouse 可空：同时建该供应商的虚拟仓（库存类型 SUPPLIER，编码 SUP-供应商编码），此时 warehouseId 留空
     */
    record SupSupplierRequest(
            String code,
            String name,
            String providerCode,
            Set<String> fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            String warehouseId,
            int slaDays,
            SupVirtualWarehouseRequest virtualWarehouse) {}

    /** 虚拟仓的发货地址（州两位字母、5 位邮编）；时区缺省 America/Los_Angeles，截单 14:00。 */
    record SupVirtualWarehouseRequest(
            String line1, String line2, String city, String state, String postalCode, String timezone) {}

    /** 修改：编码与提供方不可改。 */
    record SupSupplierUpdateRequest(
            String name,
            Set<String> fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            String warehouseId,
            int slaDays,
            int version) {}

    /** @param status ACTIVE / SUSPENDED（供应商）或 ACTIVE / DISABLED（连接） */
    record SupStatusRequest(String status) {}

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
            int version,
            String defaultShipFrom,
            Instant updatedAt) {
        static SupSupplierResponse of(SupplierView v) {
            return new SupSupplierResponse(
                    String.valueOf(v.supplierId()),
                    v.code(),
                    v.name(),
                    v.providerCode(),
                    v.fulfillmentModes(),
                    v.paymentMode(),
                    str(v.warehouseId()),
                    v.slaDays(),
                    v.status(),
                    v.version(),
                    v.defaultShipFrom(),
                    v.updatedAt());
        }
    }

    /** @param connectionId 部署配置 shop.biz.connections 里登记的连接 id（如人工供应商的 manual-main） */
    record SupConnectionRequest(String connectionId, String credentialRef, String webhookSecretRef) {}

    /** 修改连接的展示信息；引用名空 = 清除。 */
    record SupConnectionUpdateRequest(
            String credentialRef, String webhookSecretRef, Integer qpsLimit, Integer dailyBudget, int version) {}

    record SupConnectionResponse(
            String id,
            String supplierId,
            String connectionId,
            String providerCode,
            String environment,
            String status,
            String healthStatus,
            String lastError,
            String credentialRef,
            String webhookSecretRef,
            Integer qpsLimit,
            Integer dailyBudget,
            Instant lastHealthAt,
            Instant lastErrorAt,
            int version) {
        static SupConnectionResponse of(ConnectionView v) {
            return new SupConnectionResponse(
                    String.valueOf(v.id()),
                    String.valueOf(v.supplierId()),
                    v.connectionId(),
                    v.providerCode(),
                    v.environment(),
                    v.status(),
                    v.healthStatus(),
                    v.lastError(),
                    v.credentialRef(),
                    v.webhookSecretRef(),
                    v.qpsLimit(),
                    v.dailyBudget(),
                    v.lastHealthAt(),
                    v.lastErrorAt(),
                    v.version());
        }
    }

    /** 供应商虚拟仓（库存类型 SUPPLIER）下拉。 */
    record SupWarehouseOption(String warehouseId, String code, String name, String status) {}

    // ---------------------------------------------------------------- 供应商

    @Operation(operationId = "supplySuppliers", summary = "供应商列表")
    @GetMapping("/suppliers")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupSupplierResponse> suppliers() {
        return suppliers.listSuppliers().stream().map(SupSupplierResponse::of).toList();
    }

    @Operation(
            operationId = "supplyCreateSupplier",
            summary = "新建供应商（提供方 code 如 manual；虚拟仓须为 SUPPLIER 类型，或带 virtualWarehouse 一并新建）")
    @PostMapping("/suppliers")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSupplierResponse createSupplier(
            @RequestBody SupSupplierRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return support.write(
                http,
                p,
                "supply:supplier:create",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupSupplierResponse.class,
                SupSupplierResponse::supplierId,
                null,
                () -> {
                    Long warehouseId = optionalId(req.warehouseId());
                    if (req.virtualWarehouse() != null) {
                        warehouseId = createVirtualWarehouse(req, p.accountId());
                    }
                    long id = suppliers.createSupplier(new SaveSupplierCommand(
                            req.code(),
                            req.name(),
                            req.providerCode(),
                            req.fulfillmentModes(),
                            req.paymentMode(),
                            req.defaultShipFrom(),
                            warehouseId,
                            req.slaDays(),
                            null,
                            p.accountId()));
                    return SupSupplierResponse.of(suppliers.getSupplier(id));
                });
    }

    /**
     * 一键建虚拟仓（S8 步骤 1）：先查供应商编码是否已被占用，免得建出没人用的仓；库存按编码幂等，重试返回同一仓。受库存开关
     * inventory.supplier-warehouse 控制（关闭时 INV_SUPPLIER_WAREHOUSE_DISABLED）。
     */
    private long createVirtualWarehouse(SupSupplierRequest req, long operatorId) {
        String code = req.code() == null ? "" : req.code().trim();
        if (code.isEmpty() || req.name() == null || req.name().isBlank()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        if (suppliers.listSuppliers().stream().anyMatch(s -> s.code().equals(code))) {
            throw new BizException(SupplyError.SUP_SUPPLIER_CODE_DUPLICATE);
        }
        SupVirtualWarehouseRequest w = req.virtualWarehouse();
        String name = req.name().trim();
        return warehouses.createWarehouse(new SaveWarehouseCommand(
                1L,
                "SUP-" + code,
                (name.length() > 110 ? name.substring(0, 110) : name) + " (dropship)",
                "SUPPLIER",
                "PLATFORM",
                new AddressDto(w.line1(), w.line2(), w.city(), w.state(), w.postalCode(), SiteContext.country()),
                w.timezone() == null || w.timezone().isBlank()
                        ? SiteContext.businessZone().getId()
                        : w.timezone(),
                LocalTime.of(14, 0),
                Math.max(0, Math.min(req.slaDays(), 30)),
                Set.of(),
                100,
                false,
                operatorId));
    }

    @Operation(operationId = "supplyUpdateSupplier", summary = "修改供应商（编码与提供方不可改；version 不符 SUP_CONCURRENT_UPDATE）")
    @PutMapping("/suppliers/{supplierId}")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSupplierResponse updateSupplier(
            @PathVariable String supplierId,
            @RequestBody SupSupplierUpdateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        return support.write(
                http,
                p,
                "supply:supplier:update",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupSupplierResponse.class,
                SupSupplierResponse::supplierId,
                null,
                () -> {
                    SupplierView cur = suppliers.getSupplier(sid);
                    suppliers.updateSupplier(
                            sid,
                            new SaveSupplierCommand(
                                    cur.code(),
                                    req.name(),
                                    cur.providerCode(),
                                    req.fulfillmentModes(),
                                    req.paymentMode(),
                                    req.defaultShipFrom(),
                                    optionalId(req.warehouseId()),
                                    req.slaDays(),
                                    cur.returnAddressId(),
                                    p.accountId()),
                            req.version());
                    return SupSupplierResponse.of(suppliers.getSupplier(sid));
                });
    }

    @Operation(operationId = "supplySupplierStatus", summary = "启停供应商（ACTIVE / SUSPENDED；停用的不参与路由）")
    @PostMapping("/suppliers/{supplierId}/status")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSupplierResponse supplierStatus(
            @PathVariable String supplierId,
            @RequestBody SupStatusRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        return support.write(
                http,
                p,
                "supply:supplier:status",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupSupplierResponse.class,
                SupSupplierResponse::supplierId,
                Map.of("status", String.valueOf(req.status())),
                () -> {
                    suppliers.changeSupplierStatus(sid, req.status(), p.accountId());
                    return SupSupplierResponse.of(suppliers.getSupplier(sid));
                });
    }

    @Operation(operationId = "supplySupplierWarehouses", summary = "供应商虚拟仓（库存类型 SUPPLIER）下拉")
    @GetMapping("/supplier-warehouses")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupWarehouseOption> supplierWarehouses() {
        return warehouses.listWarehouses(1L).stream()
                .filter(w -> "SUPPLIER".equals(w.type()))
                .map(w -> new SupWarehouseOption(String.valueOf(w.id()), w.code(), w.name(), w.status()))
                .toList();
    }

    // ---------------------------------------------------------------- 连接

    @Operation(operationId = "supplyConnections", summary = "供应商的连接")
    @GetMapping("/suppliers/{supplierId}/connections")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupConnectionResponse> connections(@PathVariable String supplierId) {
        return suppliers.listConnections(id(supplierId)).stream()
                .map(SupConnectionResponse::of)
                .toList();
    }

    @Operation(operationId = "supplyAvailableConnections", summary = "部署配置里属于该供应商提供方、尚未被登记的连接 id（新建连接的下拉）")
    @GetMapping("/suppliers/{supplierId}/available-connections")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    List<String> availableConnections(@PathVariable String supplierId) {
        return suppliers.availableConnectionIds(id(supplierId));
    }

    @Operation(
            operationId = "supplyCreateConnection",
            summary = "登记连接（连接 id 须已在部署配置 shop.biz.connections 登记且提供方与供应商一致，否则 SUP_CONNECTION_NOT_REGISTERED）")
    @PostMapping("/suppliers/{supplierId}/connections")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupConnectionResponse createConnection(
            @PathVariable String supplierId,
            @RequestBody SupConnectionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        return support.write(
                http,
                p,
                "supply:connection:create",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupConnectionResponse.class,
                SupConnectionResponse::connectionId,
                null,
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
                    return connection(sid, rowId);
                });
    }

    @Operation(
            operationId = "supplyUpdateConnection",
            summary = "修改连接的引用名、限流与日预算（不收明文密钥；version 不符 SUP_CONCURRENT_UPDATE）")
    @PutMapping("/suppliers/{supplierId}/connections/{connectionRowId}")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupConnectionResponse updateConnection(
            @PathVariable String supplierId,
            @PathVariable String connectionRowId,
            @RequestBody SupConnectionUpdateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        long rowId = id(connectionRowId);
        return support.write(
                http,
                p,
                "supply:connection:update",
                "CONNECTION",
                idempotencyKey,
                req,
                SupConnectionResponse.class,
                SupConnectionResponse::connectionId,
                null,
                () -> {
                    connection(sid, rowId);
                    suppliers.updateConnection(
                            rowId,
                            new UpdateConnectionCommand(
                                    req.credentialRef(),
                                    req.webhookSecretRef(),
                                    null,
                                    req.qpsLimit(),
                                    req.dailyBudget(),
                                    p.accountId()),
                            req.version());
                    return connection(sid, rowId);
                });
    }

    @Operation(operationId = "supplyConnectionStatus", summary = "启停连接（ACTIVE / DISABLED）")
    @PostMapping("/suppliers/{supplierId}/connections/{connectionRowId}/status")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupConnectionResponse connectionStatus(
            @PathVariable String supplierId,
            @PathVariable String connectionRowId,
            @RequestBody SupStatusRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(supplierId);
        long rowId = id(connectionRowId);
        return support.write(
                http,
                p,
                "supply:connection:status",
                "CONNECTION",
                idempotencyKey,
                req,
                SupConnectionResponse.class,
                SupConnectionResponse::connectionId,
                Map.of("status", String.valueOf(req.status())),
                () -> {
                    connection(sid, rowId);
                    suppliers.changeConnectionStatus(rowId, req.status(), p.accountId());
                    return connection(sid, rowId);
                });
    }

    private SupConnectionResponse connection(long supplierId, long rowId) {
        return suppliers.listConnections(supplierId).stream()
                .filter(c -> c.id() == rowId)
                .findFirst()
                .map(SupConnectionResponse::of)
                .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
    }
}
