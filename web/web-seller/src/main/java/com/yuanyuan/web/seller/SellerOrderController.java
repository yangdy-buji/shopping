package com.yuanyuan.web.seller;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageLine;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipPackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.UpdateTrackingCommand;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.api.SellerOrderApi;
import com.yuanyuan.trade.api.SellerOrderApi.SellerOrderQuery;
import com.yuanyuan.trade.api.SellerOrderRowView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家自己的子单与发货（变更 iteration-5 #1066）。收货人明文只给有发货权限的员工，并且只在订单还在履约时给，查看留审计；其他情况脱敏。
 * 买家邮箱、支付方式和同一父单里别家的内容不返回。
 */
@Tag(name = "seller-order")
@RestController
@RequestMapping("/api/seller/v1")
class SellerOrderController {

    private static final Set<OrderStatus> FULFILLING = Set.of(OrderStatus.WAIT_SHIP, OrderStatus.SHIPPED);
    private static final Set<String> TABS = Set.of("TO_SHIP", "OVERDUE", "SHIPPED_NO_PICKUP", "SELLER_SHIPPED", "ALL");
    private static final int MAX_PACKAGES = 20;

    private final SellerOrderApi orders;
    private final SellerFulfillmentApi fulfillment;
    private final FulfillmentApi deliveries;
    private final SellerAudit audit;
    private static final String USER_PREFIX = "user#";

    private final TransactionTemplate tx;

    SellerOrderController(
            SellerOrderApi orders,
            SellerFulfillmentApi fulfillment,
            FulfillmentApi deliveries,
            SellerAudit audit,
            TransactionTemplate tx) {
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.deliveries = deliveries;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- 订单

    record SellerOrderRowJson(
            String orderNo,
            OrderStatus status,
            String buyer,
            int itemCount,
            String itemSummary,
            SellerMoneyJson payAmount,
            Instant createdAt,
            Instant paidAt,
            Instant shipBy) {}

    /** @param masked true = 已脱敏 */
    record SellerReceiverJson(
            String name,
            String phone,
            String line1,
            String line2,
            String city,
            String district,
            String state,
            String zip,
            boolean masked) {
        @Override
        public String toString() {
            return "SellerReceiverJson[state=" + state + "]";
        }
    }

    record SellerOrderLineJson(
            String itemId,
            String offerId,
            String title,
            String image,
            List<String> options,
            SellerMoneyJson unitPrice,
            String quantity,
            SellerMoneyJson payAmount,
            String refundedQuantity) {}

    record SellerOrderAmountsJson(
            SellerMoneyJson items,
            SellerMoneyJson discount,
            SellerMoneyJson coupon,
            SellerMoneyJson freight,
            SellerMoneyJson tax,
            SellerMoneyJson paid) {}

    record SellerDeliveryItemJson(String itemId, String quantity, String shippedQuantity) {}

    /** @param onHold 售后或风控暂停中，先不要发货 */
    record SellerDeliveryJson(
            String deliveryNo,
            String status,
            int addressVersion,
            Instant shipBy,
            boolean onHold,
            List<SellerDeliveryItemJson> items) {}

    record SellerPackageJson(
            String packageNo,
            String deliveryNo,
            String carrierCode,
            String trackingNo,
            String trackStatus,
            String latestEvent,
            Instant shippedAt,
            Instant deliveredAt,
            List<SellerDeliveryItemJson> items) {}

    record SellerOrderDetailJson(
            String orderNo,
            OrderStatus status,
            Instant createdAt,
            Instant paidAt,
            String closeReason,
            boolean cancelRequested,
            SellerReceiverJson receiver,
            List<SellerOrderLineJson> lines,
            SellerOrderAmountsJson amounts,
            SellerMoneyJson refundedAmount,
            List<SellerDeliveryJson> deliveries,
            List<SellerPackageJson> packages) {}

    @Operation(operationId = "sellerOrderList", summary = "自己的订单")
    @GetMapping("/orders")
    @RequirePermission(SellerPermissions.ORDER_READ)
    PageResult<SellerOrderRowJson> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        OrderStatus s = SellerArguments.optionalEnum(OrderStatus.class, status);
        long sellerId = SellerSessions.current(http).sellerId();
        PageResult<SellerOrderRowView> found = orders.list(new SellerOrderQuery(
                sellerId,
                s == null ? Set.of() : Set.of(s),
                null,
                null,
                createdFrom,
                createdTo,
                keyword,
                new PageQuery(page, size)));
        Map<String, Instant> deadlines = fulfillment.shipDeadlines(
                sellerId,
                found.items().stream().map(SellerOrderRowView::orderNo).toList());
        return found.map(o -> new SellerOrderRowJson(
                o.orderNo(),
                o.status(),
                buyer(o.buyerMasked()),
                o.itemCount(),
                o.itemSummary(),
                SellerMoneyJson.of(o.payAmount()),
                o.createdAt(),
                o.paidAt(),
                deadlines.get(o.orderNo())));
    }

    /** 没有邮箱的买家（中国站）是 user#加完整编号：只给商家后 4 位，够核对又不外露编号。 */
    private static String buyer(String masked) {
        return masked != null && masked.startsWith(USER_PREFIX) && masked.length() > USER_PREFIX.length() + 4
                ? USER_PREFIX + masked.substring(masked.length() - 4)
                : masked;
    }

    @Operation(operationId = "sellerOrderDetail", summary = "订单详情，含发货单与包裹")
    @GetMapping("/orders/{orderNo}")
    @RequirePermission(SellerPermissions.ORDER_READ)
    SellerOrderDetailJson detail(@PathVariable String orderNo, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        OrderDetailView d = orders.detail(me.sellerId(), orderNo);
        boolean plain = me.permissions().contains(SellerPermissions.ORDER_SHIP)
                && FULFILLING.contains(d.status())
                && d.receiver() != null;
        if (plain) {
            tx.executeWithoutResult(
                    st -> audit.record(http, "merchant:order:pii:view", "ORDER", d.orderNo(), Map.of()));
        }
        // 归属已由 orders.detail 校验；发货单再按商家过滤一次
        List<DeliveryView> own = deliveries.listDeliveries(d.orderNo()).stream()
                .filter(v -> v.sellerId() == me.sellerId())
                .toList();
        Set<String> ownNos =
                own.stream().map(DeliveryView::deliveryNo).collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new SellerOrderDetailJson(
                d.orderNo(),
                d.status(),
                d.createdAt(),
                d.paidAt(),
                d.closeReason() == null ? null : d.closeReason().name(),
                d.cancelRequested(),
                receiver(d.receiver(), plain),
                d.lines().stream()
                        .map(l -> new SellerOrderLineJson(
                                String.valueOf(l.itemId()),
                                String.valueOf(l.offerId()),
                                l.title(),
                                l.image(),
                                l.saleAttrs() == null
                                        ? List.of()
                                        : l.saleAttrs().stream()
                                                .map(SaleAttr::value)
                                                .toList(),
                                SellerMoneyJson.of(l.unitPrice()),
                                l.quantity().toString(),
                                SellerMoneyJson.of(l.payAmount()),
                                l.refundedQuantity() == null
                                        ? "0"
                                        : l.refundedQuantity().toString()))
                        .toList(),
                amounts(d.price()),
                SellerMoneyJson.of(d.refundedAmount()),
                own.stream().map(SellerOrderController::delivery).toList(),
                deliveries.listPackages(d.orderNo()).stream()
                        .filter(p -> ownNos.contains(p.bizNo()))
                        .map(SellerOrderController::pkg)
                        .toList());
    }

    private static SellerOrderAmountsJson amounts(PriceBreakdownView p) {
        return p == null
                ? null
                : new SellerOrderAmountsJson(
                        SellerMoneyJson.of(p.itemAmount()),
                        SellerMoneyJson.of(p.orderPromo()),
                        SellerMoneyJson.of(p.coupon()),
                        SellerMoneyJson.of(p.freight()),
                        SellerMoneyJson.of(p.tax()),
                        SellerMoneyJson.of(p.payAmount()));
    }

    static SellerReceiverJson receiver(ReceiverSnapshot r, boolean plain) {
        if (r == null) {
            return null;
        }
        return plain
                ? new SellerReceiverJson(
                        r.name(), r.phone(), r.line1(), r.line2(), r.city(), r.district(), r.state(), r.zip(), false)
                : new SellerReceiverJson(
                        r.name() == null ? null : PiiMasker.maskName(r.name()),
                        r.phone() == null ? null : PiiMasker.maskPhone(r.phone()),
                        "***",
                        null,
                        r.city(),
                        null,
                        r.state(),
                        null,
                        true);
    }

    private static SellerDeliveryJson delivery(DeliveryView v) {
        return new SellerDeliveryJson(
                v.deliveryNo(),
                v.status().name(),
                v.addressVersion(),
                v.currentShipBy() == null ? v.promisedShipBy() : v.currentShipBy(),
                v.riskHold() || (v.aftersaleHold() != null && !"NONE".equals(v.aftersaleHold())),
                v.items().stream()
                        .map(i -> new SellerDeliveryItemJson(
                                String.valueOf(i.itemId()),
                                i.quantity().toString(),
                                i.shippedQuantity().toString()))
                        .toList());
    }

    private static SellerPackageJson pkg(PackageView p) {
        return new SellerPackageJson(
                p.packageNo(),
                p.bizNo(),
                p.carrierCode(),
                p.trackingNo(),
                p.trackStatus() == null ? null : p.trackStatus().name(),
                p.latestEvent(),
                p.outboundAt(),
                p.deliveredAt(),
                p.items().stream()
                        .map(i -> new SellerDeliveryItemJson(
                                String.valueOf(i.itemId()),
                                i.quantity().toString(),
                                i.quantity().toString()))
                        .toList());
    }

    // ---------------------------------------------------------------- 发货

    record SellerDeliveryRowJson(
            String deliveryNo,
            String orderNo,
            String items,
            String destination,
            String status,
            String trackingNo,
            boolean addressChanged,
            int addressVersion,
            Instant shipBy) {}

    record SellerCarrierJson(String carrierCode, String name, String trackingPattern, boolean nameAndUrlRequired) {}

    record SellerShipItemJson(String itemId, String quantity) {}

    /** @param carrierName 与 trackingUrl 一起，只在承运商为 OTHER 时填 */
    record SellerShipPackageJson(
            String carrierCode,
            String carrierName,
            String trackingUrl,
            String trackingNo,
            List<SellerShipItemJson> items) {}

    /** @param addressVersion 发货单上的地址版本：买家刚改过地址时会被拒绝，刷新后再发 */
    record SellerShipRequest(int addressVersion, List<SellerShipPackageJson> packages) {}

    record SellerShipResultJson(String deliveryNo, String status, List<String> packageNos, boolean allShipped) {}

    record SellerTrackingRequest(String carrierCode, String trackingNo) {}

    @Operation(
            operationId = "sellerDeliveryList",
            summary = "发货单；tab = TO_SHIP / OVERDUE / SHIPPED_NO_PICKUP / SELLER_SHIPPED / ALL")
    @GetMapping("/deliveries")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    PageResult<SellerDeliveryRowJson> deliveries(
            @RequestParam(defaultValue = "TO_SHIP") String tab,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        if (!TABS.contains(tab)) {
            throw SellerArguments.invalid();
        }
        return fulfillment
                .listDeliveryOrders(new DeliveryOrderQuery(
                        SellerSessions.current(http).sellerId(), tab, null, null, keyword, new PageQuery(page, size)))
                .map(d -> new SellerDeliveryRowJson(
                        d.deliveryNo(),
                        d.orderNo(),
                        d.itemsSummary(),
                        d.shipToCityState(),
                        d.status().name(),
                        d.trackingNo(),
                        d.addressChanged(),
                        d.addressVersion(),
                        d.currentShipBy() == null ? d.promisedShipBy() : d.currentShipBy()));
    }

    @Operation(operationId = "sellerCarriers", summary = "可选的承运商")
    @GetMapping("/carriers")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    List<SellerCarrierJson> carriers() {
        return fulfillment.listSellerCarriers().stream()
                .map(c -> new SellerCarrierJson(c.carrierCode(), c.name(), c.trackingRegex(), c.requireNameAndUrl()))
                .toList();
    }

    @Operation(operationId = "sellerShip", summary = "填运单号发货；可分多个包裹、分多次发")
    @PostMapping("/deliveries/{deliveryNo}/ship")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    SellerShipResultJson ship(
            @PathVariable String deliveryNo, @RequestBody SellerShipRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (req.packages() == null || req.packages().isEmpty() || req.packages().size() > MAX_PACKAGES) {
            throw SellerArguments.invalid();
        }
        List<ShipPackageInput> packages = req.packages().stream()
                .map(p -> {
                    if (p.trackingNo() == null || p.trackingNo().isBlank()) {
                        throw SellerArguments.invalid();
                    }
                    return new ShipPackageInput(
                            p.carrierCode(),
                            p.carrierName(),
                            p.trackingUrl(),
                            p.trackingNo(),
                            p.items() == null
                                    ? null
                                    : p.items().stream()
                                            .map(i -> new PackageLine(
                                                    SellerArguments.id(i.itemId()),
                                                    SellerArguments.quantity(i.quantity())))
                                            .toList());
                })
                .toList();
        ShipResult r = tx.execute(st -> {
            ShipResult shipped = fulfillment.shipBySeller(
                    new ShipCommand(me.sellerId(), deliveryNo, req.addressVersion(), packages, null, me.staffId()));
            audit.record(http, "merchant:order:ship", "DELIVERY", deliveryNo, Map.of());
            return shipped;
        });
        return new SellerShipResultJson(r.deliveryNo(), r.status().name(), r.packageNos(), r.allShipped());
    }

    @Operation(operationId = "sellerTrackingUpdate", summary = "改错填的运单号")
    @PutMapping("/packages/{packageNo}/tracking")
    @RequirePermission(SellerPermissions.ORDER_SHIP)
    void updateTracking(
            @PathVariable String packageNo, @RequestBody SellerTrackingRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (req.trackingNo() == null || req.trackingNo().isBlank()) {
            throw SellerArguments.invalid();
        }
        tx.executeWithoutResult(st -> {
            fulfillment.updateTrackingNo(new UpdateTrackingCommand(
                    me.sellerId(), packageNo, req.carrierCode(), req.trackingNo(), me.staffId()));
            audit.record(http, "merchant:order:tracking", "PACKAGE", packageNo, Map.of());
        });
    }
}
