package com.yuanyuan.web.admin.supply;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.supply.api.ManualFulfillmentApi;
import com.yuanyuan.supply.api.ManualFulfillmentApi.AcceptCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.DeliveredCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ManualPoView;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ManualTab;
import com.yuanyuan.supply.api.ManualFulfillmentApi.RejectCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ShipCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ShipLine;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 人工采购单（平台 SPI 计划 S4，变更 platform-spi #350–#369；菜单「供应链 → 人工采购单」）：待接单 / 待发货 / 已发货三个页签，接单、录入运单号、
 * 签收、拒单。权限 supply:operate；写操作带 Idempotency-Key，成功后写审计（业务在供应链自己的事务里提交，接单后还要在事务外续传，所以审计在其后
 * 单独记录）。收件信息列表只给掩码，「查看收件信息」返回明文并写审计。承运商下拉来自履约的承运商字典，录入时校验编码在字典里。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/manual")
class ManualSupplyAdminController {

    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private final ManualFulfillmentApi manual;
    private final SellerFulfillmentApi seller;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    ManualSupplyAdminController(
            ManualFulfillmentApi manual, SellerFulfillmentApi seller, AuditApi audit, AdminIdempotency idempotency) {
        this.manual = manual;
        this.seller = seller;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    // ---------------------------------------------------------------- DTO

    /** 金额 {"amount":"19.99","currency":"USD"}（API 与鉴权规范 §2）。 */
    record SupMoney(String amount, String currency) {
        static SupMoney of(Money m) {
            return m == null
                    ? null
                    : new SupMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record ManualPoLineResponse(
            String itemId,
            String offerId,
            String extVariantId,
            int orderQty,
            int sourceQty,
            SupMoney expectedUnitCost) {}

    record ManualShipmentResponse(
            String trackingNo, String carrierCode, String carrierName, String status, Instant shippedAt) {}

    /** id 等 64 位整数以字符串返回（前端 number 精度）。 */
    record ManualPoResponse(
            String poNo,
            String deliveryNo,
            String orderNo,
            String supplierId,
            String supplierName,
            String connectionId,
            String status,
            String stage,
            String extOrderId,
            SupMoney expectedTotal,
            SupMoney actualTotal,
            String shipToMasked,
            String shipToState,
            List<ManualPoLineResponse> lines,
            List<ManualShipmentResponse> shipments,
            Instant promisedShipBy,
            Instant createdAt,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            String rejectCode) {

        static ManualPoResponse of(ManualPoView v) {
            return new ManualPoResponse(
                    v.poNo(),
                    v.deliveryNo(),
                    v.orderNo(),
                    String.valueOf(v.supplierId()),
                    v.supplierName(),
                    v.connectionId(),
                    v.status(),
                    v.stage(),
                    v.extOrderId(),
                    SupMoney.of(v.expectedTotal()),
                    SupMoney.of(v.actualTotal()),
                    v.shipToMasked(),
                    v.shipToState(),
                    v.lines().stream()
                            .map(l -> new ManualPoLineResponse(
                                    String.valueOf(l.itemId()),
                                    String.valueOf(l.offerId()),
                                    l.extVariantId(),
                                    l.orderQty(),
                                    l.sourceQty(),
                                    SupMoney.of(l.expectedUnitCost())))
                            .toList(),
                    v.shipments().stream()
                            .map(s -> new ManualShipmentResponse(
                                    s.trackingNo(), s.carrierCode(), s.carrierName(), s.status(), s.shippedAt()))
                            .toList(),
                    v.promisedShipBy(),
                    v.createdAt(),
                    v.submittedAt(),
                    v.acceptedAt(),
                    v.shippedAt(),
                    v.deliveredAt(),
                    v.rejectCode());
        }
    }

    record ManualShipToResponse(
            String name,
            String phone,
            String email,
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country) {}

    record ManualCarrier(String carrierCode, String name, String trackingRegex) {}

    /** @param extOrderId 供应商订单号，可空；actualTotal 实付，可空（空取预期总额） */
    record ManualAcceptRequest(String extOrderId, SupMoney actualTotal) {}

    record ManualShipLineRequest(String itemId, int quantity) {}

    /** @param lines 部分发货时逐行填写（订单行与平台件数），空 = 整单 */
    record ManualShipRequest(
            String carrierCode, String carrierName, String trackingNo, List<ManualShipLineRequest> lines) {}

    record ManualRejectRequest(String reasonCode) {}

    // ---------------------------------------------------------------- 查询

    @Operation(
            operationId = "supplyManualList",
            summary = "人工采购单列表（tab = AWAITING_ACCEPT / AWAITING_SHIPMENT / SHIPPED；收件信息为掩码）")
    @GetMapping("/purchase-orders")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<ManualPoResponse> list(
            @RequestParam(defaultValue = "AWAITING_ACCEPT") String tab, @RequestParam(defaultValue = "50") int limit) {
        ManualTab t;
        try {
            t = ManualTab.valueOf(tab);
        } catch (IllegalArgumentException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return manual.list(t, limit).stream().map(ManualPoResponse::of).toList();
    }

    @Operation(operationId = "supplyManualGet", summary = "人工采购单详情（收件信息为掩码）")
    @GetMapping("/purchase-orders/{poNo}")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualPoResponse get(@PathVariable String poNo) {
        return ManualPoResponse.of(manual.get(poNo));
    }

    @Operation(operationId = "supplyManualShipTo", summary = "查看收件信息明文（发给供应商用；写审计）")
    @GetMapping("/purchase-orders/{poNo}/ship-to")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualShipToResponse shipTo(@PathVariable String poNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        ShipToDto s = manual.shipTo(poNo);
        record(http, p, "supply:manual:view-ship-to", poNo, Map.of());
        return new ManualShipToResponse(
                s.name(), s.phone(), s.email(), s.line1(), s.line2(), s.city(), s.state(), s.postalCode(), s.country());
    }

    @Operation(operationId = "supplyManualCarriers", summary = "录入运单号的承运商字典（同发货弹窗）")
    @GetMapping("/carriers")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    List<ManualCarrier> carriers() {
        return seller.listSellerCarriers().stream()
                .map(c -> new ManualCarrier(c.carrierCode(), c.name(), c.trackingRegex()))
                .toList();
    }

    // ---------------------------------------------------------------- 录入

    /** @param available 供应商告知的现货件数（货源件数） */
    record ManualStockRequest(String supplierId, String extVariantId, long available) {}

    record ManualStockResponse(String supplierId, String extVariantId, long available, int syncedBindings) {}

    @Operation(
            operationId = "supplyManualStock",
            summary = "录入人工货源库存（同步绑定商品的虚拟仓可售数：可售 = 件数 − 安全水位，默认水位 max(5, 件数 × 10%)）")
    @PostMapping("/stock")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualStockResponse stock(
            @RequestBody ManualStockRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(), "supply.manual.stock", idempotencyKey, req, ManualStockResponse.class, () -> {
                    ManualFulfillmentApi.StockReport r = manual.reportStock(new ManualFulfillmentApi.StockCommand(
                            id(req.supplierId()), req.extVariantId(), req.available(), p.accountId()));
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "supply:manual:stock",
                            "SOURCE_VARIANT",
                            r.supplierId() + ":" + r.extVariantId(),
                            Map.of("available", r.available(), "syncedBindings", r.syncedBindings()),
                            null,
                            http.getRemoteAddr()));
                    return new ManualStockResponse(
                            String.valueOf(r.supplierId()), r.extVariantId(), r.available(), r.syncedBindings());
                });
    }

    @Operation(
            operationId = "supplyManualAccept",
            summary = "接单：录入供应商订单号与实付，采购单立即受理（发 PurchaseOrderAccepted、SupplierCostIncurred）")
    @PostMapping("/purchase-orders/{poNo}/accept")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualPoResponse accept(
            @PathVariable String poNo,
            @RequestBody(required = false) ManualAcceptRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        ManualAcceptRequest body = req == null ? new ManualAcceptRequest(null, null) : req;
        Money total = money(body.actualTotal());
        return write(http, p, "supply:manual:accept", poNo, idempotencyKey, body, () -> {
            ManualPoView v = manual.accept(new AcceptCommand(poNo, body.extOrderId(), total, p.accountId()));
            return detail(v, Map.of("extOrderId", String.valueOf(v.extOrderId())));
        });
    }

    @Operation(
            operationId = "supplyManualShip",
            summary = "录入运单号（承运商须在字典里；同一运单号重复录入不重复发货）：采购单已发货，发 SupplierShipmentCreated")
    @PostMapping("/purchase-orders/{poNo}/ship")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualPoResponse ship(
            @PathVariable String poNo,
            @RequestBody ManualShipRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req == null
                || req.carrierCode() == null
                || seller.listSellerCarriers().stream()
                        .noneMatch(c -> c.carrierCode().equals(req.carrierCode().trim()))) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        List<ShipLine> lines = req.lines() == null
                ? List.of()
                : req.lines().stream()
                        .map(l -> new ShipLine(id(l.itemId()), l.quantity()))
                        .toList();
        return write(http, p, "supply:manual:ship", poNo, idempotencyKey, req, () -> {
            ManualPoView v = manual.ship(new ShipCommand(
                    poNo, req.carrierCode().trim(), req.carrierName(), req.trackingNo(), lines, p.accountId()));
            return detail(v, Map.of("carrierCode", req.carrierCode().trim(), "trackingNo", req.trackingNo()));
        });
    }

    @Operation(operationId = "supplyManualDelivered", summary = "登记签收（承运商追踪之外的兜底）")
    @PostMapping("/purchase-orders/{poNo}/delivered")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualPoResponse delivered(
            @PathVariable String poNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return write(
                http,
                p,
                "supply:manual:delivered",
                poNo,
                idempotencyKey,
                Map.of("poNo", poNo),
                () -> detail(manual.markDelivered(new DeliveredCommand(poNo, p.accountId())), Map.of()));
    }

    @Operation(
            operationId = "supplyManualReject",
            summary = "拒单（只对未受理的单；OUT_OF_STOCK / PRODUCT_DELISTED / PRICE_CHANGED 会换备用货源，其他原因直接失败）")
    @PostMapping("/purchase-orders/{poNo}/reject")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    ManualPoResponse reject(
            @PathVariable String poNo,
            @RequestBody ManualRejectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        String reason = req == null ? null : req.reasonCode();
        return write(
                http,
                p,
                "supply:manual:reject",
                poNo,
                idempotencyKey,
                req,
                () -> detail(
                        manual.reject(new RejectCommand(poNo, reason, p.accountId())),
                        Map.of("reasonCode", String.valueOf(reason))));
    }

    // ---------------------------------------------------------------- 工具

    /** 写操作：业务 → 审计（detail 不带个人信息）→ 响应；Idempotency-Key 重放返回第一次的响应、不重复审计。 */
    private ManualPoResponse write(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String poNo,
            String idempotencyKey,
            Object body,
            Supplier<Done> call) {
        return idempotency.run(
                "admin:" + p.accountId(),
                "supply.manual." + action,
                idempotencyKey,
                body,
                ManualPoResponse.class,
                () -> {
                    Done d = call.get();
                    record(http, p, action, poNo, d.detail());
                    return ManualPoResponse.of(d.view());
                });
    }

    private record Done(ManualPoView view, Map<String, Object> detail) {}

    private static Done detail(ManualPoView v, Map<String, Object> extra) {
        Map<String, Object> d = new LinkedHashMap<>(extra);
        d.put("status", v.status());
        return new Done(v, d);
    }

    private void record(
            HttpServletRequest http, SessionPrincipal p, String action, String poNo, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", p.accountId(), 1L, action, "PURCHASE_ORDER", poNo, detail, null, http.getRemoteAddr()));
    }

    private static Money money(SupMoney m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return null;
        }
        String a = m.amount().trim();
        if (!AMOUNT.matcher(a).matches()
                || m.currency() != null
                        && !m.currency().isBlank()
                        && !SiteContext.currencyCode().equals(m.currency())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return Money.of(new BigDecimal(a), SiteContext.currency());
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }
}
