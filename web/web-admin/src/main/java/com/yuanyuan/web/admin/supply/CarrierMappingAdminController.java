package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplierAdminApi.CarrierMappingView;
import com.yuanyuan.supply.api.SupplierAdminApi.SaveCarrierMappingCommand;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：承运商映射（供应商写的承运商名称 → 平台承运商编码；平台 SPI 计划 S8 步骤 6，变更 platform-spi #395）。保存时校验平台编码在履约的
 * 承运商字典里（{@code SellerFulfillmentApi.listSellerCarriers}）；停用即 active = false。读 supply:read，增改停 supply:manage。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/carrier-mappings")
class CarrierMappingAdminController {

    private final SupplierAdminApi suppliers;
    private final SellerFulfillmentApi seller;
    private final SupplyAdminSupport support;

    CarrierMappingAdminController(SupplierAdminApi suppliers, SellerFulfillmentApi seller, SupplyAdminSupport support) {
        this.suppliers = suppliers;
        this.seller = seller;
        this.support = support;
    }

    record SupCarrierMapping(String id, String supplierId, String extCarrierName, String carrierCode, boolean active) {
        static SupCarrierMapping of(CarrierMappingView v) {
            return new SupCarrierMapping(
                    String.valueOf(v.id()),
                    String.valueOf(v.supplierId()),
                    v.extCarrierName(),
                    v.carrierCode(),
                    v.active());
        }
    }

    /** @param extCarrierName 供应商写的名称（保存时去首尾空白、小写） */
    record SupCarrierMappingRequest(String supplierId, String extCarrierName, String carrierCode, boolean active) {}

    record SupCarrierOption(String carrierCode, String name) {}

    @Operation(operationId = "supplyCarrierMappings", summary = "某供应商的承运商映射")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupCarrierMapping> list(@RequestParam String supplierId) {
        return suppliers.listCarrierMappings(id(supplierId)).stream()
                .map(SupCarrierMapping::of)
                .toList();
    }

    @Operation(operationId = "supplyPlatformCarriers", summary = "平台承运商字典（映射目标下拉）")
    @GetMapping("/carriers")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupCarrierOption> carriers() {
        return seller.listSellerCarriers().stream()
                .map(c -> new SupCarrierOption(c.carrierCode(), c.name()))
                .toList();
    }

    @Operation(operationId = "supplySaveCarrierMapping", summary = "新增或修改映射（按供应商 + 规范化名称；平台编码须在承运商字典里）")
    @PostMapping
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupCarrierMapping save(
            @RequestBody SupCarrierMappingRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(req.supplierId());
        String code = req.carrierCode() == null ? "" : req.carrierCode().trim();
        if (seller.listSellerCarriers().stream().noneMatch(c -> c.carrierCode().equals(code))) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return support.write(
                http,
                p,
                "supply:carrier-mapping:save",
                "SUPPLIER",
                idempotencyKey,
                req,
                SupCarrierMapping.class,
                SupCarrierMapping::supplierId,
                null,
                () -> {
                    long mid = suppliers.saveCarrierMapping(new SaveCarrierMappingCommand(
                            sid, req.extCarrierName(), code, req.active(), p.accountId()));
                    return suppliers.listCarrierMappings(sid).stream()
                            .filter(m -> m.id() == mid)
                            .findFirst()
                            .map(SupCarrierMapping::of)
                            .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
                });
    }
}
