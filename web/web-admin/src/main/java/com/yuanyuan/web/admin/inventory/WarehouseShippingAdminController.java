package com.yuanyuan.web.admin.inventory;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仓库的发货地址与仓到省份时效（中国站后台，C4-2d2，变更 cn-#47）。发货地址存 fulfillment 的 ship_from_address（同时是退货收件地址、
 * 快递鸟电子面单寄件人）；中国地址以区县级 regionCode 为准，省市区名称由服务端按行政区划回填。省份时效供选仓规则 NEAREST_PROVINCE（cn-#35）。
 * 权限点 inventory:warehouse；写操作与审计在同一事务。
 */
@Tag(name = "admin-warehouse")
@RestController
@RequestMapping("/api/admin/v1/inventory/warehouses/{warehouseId}")
class WarehouseShippingAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final SellerFulfillmentApi fulfillment;
    private final WarehouseAdminApi warehouses;
    private final GeoRegionApi geo;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    WarehouseShippingAdminController(
            SellerFulfillmentApi fulfillment,
            WarehouseAdminApi warehouses,
            GeoRegionApi geo,
            AuditApi audit,
            TransactionTemplate tx) {
        this.fulfillment = fulfillment;
        this.warehouses = warehouses;
        this.geo = geo;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * 发货地址。中国地址：state 为省份名、city 为城市名、district 为区县名（保存时由 regionCode 回填，不信任前端名称），zip 选填；美国地址：state
     * 为两位州代码、zip 必填，district 与 regionCode 为空。
     */
    record ShipFromItem(
            String name,
            String company,
            String street1,
            String street2,
            String city,
            String district,
            String state,
            String zip,
            String country,
            String regionCode,
            String phone) {}

    /** @param configured 是否已登记；未登记时打单用仓库地址，address 为空 */
    record WarehouseShipFrom(boolean configured, ShipFromItem address) {}

    record ShipFromSaveRequest(
            @NotBlank String name,
            String company,
            @NotBlank String street1,
            String street2,
            String city,
            String district,
            String state,
            String zip,
            String country,
            String regionCode,
            @NotBlank String phone) {}

    /** @param provinceCode 省级行政区划代码前两位（如 33 浙江） */
    record ProvinceTransitItem(@NotBlank String provinceCode, int transitDays) {}

    record ProvinceTransitRequest(@NotNull List<@Valid ProvinceTransitItem> rows) {}

    @Operation(operationId = "adminWarehouseShipFrom", summary = "仓库发货地址（同时是退货收件地址）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @GetMapping("/ship-from")
    WarehouseShipFrom shipFrom(@PathVariable String warehouseId) {
        long id = InventoryAdminController.id(warehouseId);
        return fulfillment
                .getShipFrom(SELLER, id)
                .map(a -> new WarehouseShipFrom(
                        true,
                        new ShipFromItem(
                                a.name(),
                                a.company(),
                                a.street1(),
                                a.street2(),
                                a.city(),
                                a.district(),
                                a.state(),
                                a.zip(),
                                a.country(),
                                a.regionCode(),
                                a.phone())))
                .orElse(new WarehouseShipFrom(false, null));
    }

    @Operation(operationId = "adminSaveWarehouseShipFrom", summary = "保存仓库发货地址（中国地址按区县代码回填省市区）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/ship-from")
    void saveShipFrom(
            @PathVariable String warehouseId, @Valid @RequestBody ShipFromSaveRequest req, HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        long operator = Auth.admin(http).accountId();
        ShipFromDto dto = resolved(id, req);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("country", dto.country() == null ? "" : dto.country());
        if (dto.regionCode() != null) {
            detail.put("regionCode", dto.regionCode());
        }
        tx.executeWithoutResult(s -> {
            fulfillment.saveShipFrom(SELLER, dto, operator);
            record(http, operator, "inventory:warehouse:ship-from", warehouseId, detail);
        });
    }

    @Operation(operationId = "adminWarehouseProvinceTransit", summary = "仓到省份时效（中国站选仓按省份就近）")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @GetMapping("/province-transit")
    List<ProvinceTransitItem> provinceTransit(@PathVariable String warehouseId) {
        long id = InventoryAdminController.id(warehouseId);
        return warehouses.listProvinceTransit(SELLER, id).stream()
                .map(r -> new ProvinceTransitItem(r.provinceCode(), r.transitDays()))
                .toList();
    }

    @Operation(operationId = "adminReplaceWarehouseProvinceTransit", summary = "整体替换仓到省份时效")
    @RequirePermission(Permissions.INVENTORY_WAREHOUSE)
    @PutMapping("/province-transit")
    void replaceProvinceTransit(
            @PathVariable String warehouseId, @Valid @RequestBody ProvinceTransitRequest req, HttpServletRequest http) {
        long id = InventoryAdminController.id(warehouseId);
        long operator = Auth.admin(http).accountId();
        List<ProvinceTransitDto> rows = req.rows().stream()
                .map(r -> new ProvinceTransitDto(r.provinceCode(), r.transitDays()))
                .toList();
        tx.executeWithoutResult(s -> {
            warehouses.replaceProvinceTransit(SELLER, id, rows, operator);
            record(http, operator, "inventory:warehouse:province-transit", warehouseId, Map.of("count", rows.size()));
        });
    }

    // ---------------------------------------------------------------- 内部

    /** 中国地址（国家 CN 或带 regionCode）按区划回填省市区名称；区划须是启用的末级。 */
    ShipFromDto resolved(long warehouseId, ShipFromSaveRequest r) {
        String code = r.regionCode() == null || r.regionCode().isBlank()
                ? null
                : r.regionCode().strip();
        boolean china = "CN".equals(r.country()) || code != null;
        if (!china) {
            return new ShipFromDto(
                    warehouseId,
                    r.name(),
                    r.company(),
                    r.street1(),
                    r.street2(),
                    r.city(),
                    null,
                    r.state(),
                    r.zip(),
                    r.country(),
                    null,
                    r.phone());
        }
        ChinaRegions.Names names = ChinaRegions.resolve(geo, code);
        if (names == null) {
            throw new BizException(
                    FulfillmentError.FUL_SHIP_FROM_INVALID,
                    MessageText.variant(FulfillmentError.FUL_SHIP_FROM_INVALID, "chinaRegion"));
        }
        return new ShipFromDto(
                warehouseId,
                r.name(),
                r.company(),
                r.street1(),
                r.street2(),
                names.city(),
                names.district(),
                names.province(),
                r.zip(),
                "CN",
                code,
                r.phone());
    }

    private void record(
            HttpServletRequest http, long operator, String action, String targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", operator, SELLER, action, "WAREHOUSE", targetId, detail, null, http.getRemoteAddr()));
    }
}
