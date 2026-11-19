package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.decimal;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.optionalId;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：商品（offer）↔ 货源变体绑定（平台 SPI 计划 S4 的绑定接口 + S8 的列表与停用，变更 platform-spi #358、#390）。写入只经
 * {@code BindingApi}（评审页 A3）。读 supply:read；绑定与停用 supply:manage。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply")
class BindingAdminController {

    private final BindingApi bindings;
    private final SupplyAdminSupport support;

    BindingAdminController(BindingApi bindings, SupplyAdminSupport support) {
        this.bindings = bindings;
        this.support = support;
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
            boolean active,
            String productId,
            String stockCap,
            int version) {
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
                    v.active(),
                    String.valueOf(v.productId()),
                    v.stockCap() == null ? null : v.stockCap().toPlainString(),
                    v.version());
        }
    }

    @Operation(operationId = "supplyBindings", summary = "货源绑定：带 offerId 时为该商品的全部绑定，否则按供应商列出（含停用，最近更新的在前）")
    @GetMapping("/bindings")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupBindingResponse> bindings(
            @RequestParam(required = false) String offerId,
            @RequestParam(required = false) String supplierId,
            @RequestParam(defaultValue = "false") boolean activeOnly,
            @RequestParam(defaultValue = "200") int limit) {
        List<BindingView> list = offerId != null && !offerId.isBlank()
                ? bindings.listByOffer(id(offerId))
                : bindings.list(optionalId(supplierId), activeOnly, limit(limit, 500));
        return list.stream()
                .filter(b -> !activeOnly || b.active())
                .map(SupBindingResponse::of)
                .toList();
    }

    @Operation(operationId = "supplyBind", summary = "绑定商品与货源变体（虚拟仓须为供应商登记的虚拟仓；同一 offer + 供应商 + 变体再绑定即修改）")
    @PostMapping("/bindings")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupBindingResponse bind(
            @RequestBody SupBindingRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        BigDecimal cap = req.stockCap() == null || req.stockCap().isBlank() ? null : decimal(req.stockCap());
        if (cap != null && cap.signum() < 0) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return support.write(
                http,
                p,
                "supply:binding:create",
                "BINDING",
                idempotencyKey,
                req,
                SupBindingResponse.class,
                SupBindingResponse::bindingId,
                null,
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

    @Operation(operationId = "supplyUnbind", summary = "停用绑定（不删除，历史采购单仍引用；再次绑定即重新启用）")
    @PostMapping("/bindings/{bindingId}/unbind")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupBindingResponse unbind(
            @PathVariable String bindingId,
            @RequestParam String offerId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long bid = id(bindingId);
        long oid = id(offerId);
        return support.write(
                http,
                p,
                "supply:binding:unbind",
                "BINDING",
                idempotencyKey,
                Map.of("bindingId", bindingId, "offerId", offerId),
                SupBindingResponse.class,
                SupBindingResponse::bindingId,
                null,
                () -> {
                    bindings.unbind(bid, p.accountId());
                    return bindings.listByOffer(oid).stream()
                            .filter(b -> b.bindingId() == bid)
                            .findFirst()
                            .map(SupBindingResponse::of)
                            .orElseThrow(() -> new BizException(SupplyError.SUP_BINDING_NOT_FOUND));
                });
    }
}
