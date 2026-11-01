package com.yuanyuan.web.admin.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.LimitScope;
import com.yuanyuan.trade.api.LimitWindow;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PurchaseLimitApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.api.SellerOrderRowView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台订单查询（管理后台 #10 订单列表与详情，迭代 2 只读）与商品编辑页的限购设置（#29，PurchaseLimitApi）。
 * 订单：运营视角（OpsOrderApi），权限 trade:order:read；收货人信息默认脱敏，持有 user:read 才显示明文。按买家邮箱查询需用户模块的邮箱索引接口，迭代 2 不提供（变更 #90）。
 * 限购：权限 product:offer，写操作在交易模块内与审计同一事务。id 与金额以字符串返回。
 */
@Tag(name = "admin-trade")
@RestController
@RequestMapping("/api/admin/v1")
class OrderAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final OpsOrderApi ops;
    private final PurchaseLimitApi limits;

    private final AdminIdempotency idempotency;

    OrderAdminController(OpsOrderApi ops, PurchaseLimitApi limits, AdminIdempotency idempotency) {
        this.ops = ops;
        this.limits = limits;
        this.idempotency = idempotency;
    }

    record OrderMoney(String amount, String currency) {
        static OrderMoney of(Money m) {
            return m == null
                    ? null
                    : new OrderMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record OrderRow(
            String orderNo,
            String parentOrderNo,
            String status,
            String buyerMasked,
            int itemCount,
            OrderMoney payAmount,
            Instant createdAt,
            Instant paidAt) {}

    record OrderPage(List<OrderRow> items, long total, int page, int size) {}

    record OrderLine(
            String itemId,
            String itemType,
            String offerId,
            String title,
            List<String> saleAttrs,
            OrderMoney unitPrice,
            String quantity,
            OrderMoney discount,
            OrderMoney payAmount) {}

    record OrderReceiver(String name, String phone, String email, String address, String state, String zip) {}

    record OrderPrice(
            OrderMoney itemAmount,
            OrderMoney orderPromo,
            OrderMoney coupon,
            OrderMoney freight,
            OrderMoney shippingDiscount,
            OrderMoney tax,
            OrderMoney regulatoryFee,
            OrderMoney payAmount) {}

    record OrderAction(String code, boolean enabled, String reason) {}

    record OrderDetail(
            String orderNo,
            String parentOrderNo,
            String sellerId,
            String status,
            String statusText,
            OrderReceiver receiver,
            List<OrderLine> lines,
            OrderPrice price,
            String paymentMethodBrief,
            Instant payDeadline,
            Instant createdAt,
            Instant paidAt,
            String closeReason,
            List<OrderAction> actions) {}

    record OrderLogItem(
            String event, String from, String to, String operatorType, String operatorId, String remark, Instant at) {}

    record LimitRequest(
            String id,
            String scope,
            String scopeId,
            String perOrderMax,
            String perBuyerMax,
            String window,
            List<String> dimensions,
            Boolean refundReturns,
            Boolean hot,
            Instant startAt,
            Instant endAt,
            Integer priority) {}

    record LimitItem(
            String id,
            String scope,
            String scopeId,
            String perOrderMax,
            String perBuyerMax,
            String window,
            boolean hot,
            String status) {}

    record LimitIdResponse(String id) {}

    @Operation(summary = "订单查询（订单号、父单号、买家 id、状态、创建时间）")
    @GetMapping("/orders")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    OrderPage search(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String parentOrderNo,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Set<OrderStatus> st = statuses == null || statuses.isEmpty()
                ? Set.of()
                : statuses.stream()
                        .map(OrderAdminController::status)
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(OrderStatus.class)));
        PageResult<SellerOrderRowView> r = ops.search(new OpsOrderApi.OpsOrderQuery(
                blank(orderNo),
                blank(parentOrderNo),
                userId == null || userId.isBlank() ? null : id(userId),
                null,
                st,
                createdFrom,
                createdTo,
                new PageQuery(page, Math.min(size, 100))));
        return new OrderPage(
                r.items().stream()
                        .map(o -> new OrderRow(
                                o.orderNo(),
                                o.parentOrderNo(),
                                o.status().name(),
                                o.buyerMasked(),
                                o.itemCount(),
                                OrderMoney.of(o.payAmount()),
                                o.createdAt(),
                                o.paidAt()))
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    @Operation(summary = "订单详情（收货人默认脱敏，持有 user:read 显示明文）")
    @GetMapping("/orders/{orderNo}")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    OrderDetail detail(@PathVariable String orderNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        OrderDetailView d = ops.detail(orderNo);
        boolean plain = p.hasPermission(Permissions.USER_READ);
        return new OrderDetail(
                d.orderNo(),
                d.parentOrderNo(),
                String.valueOf(d.sellerId()),
                d.status().name(),
                d.statusText(),
                receiver(d.receiver(), plain),
                d.lines().stream()
                        .map(l -> new OrderLine(
                                String.valueOf(l.itemId()),
                                l.itemType().name(),
                                String.valueOf(l.offerId()),
                                l.title(),
                                l.saleAttrs().stream().map(SaleAttr::value).toList(),
                                OrderMoney.of(l.unitPrice()),
                                l.quantity().toString(),
                                OrderMoney.of(l.discount()),
                                OrderMoney.of(l.payAmount())))
                        .toList(),
                d.price() == null
                        ? null
                        : new OrderPrice(
                                OrderMoney.of(d.price().itemAmount()),
                                OrderMoney.of(d.price().orderPromo()),
                                OrderMoney.of(d.price().coupon()),
                                OrderMoney.of(d.price().freight()),
                                OrderMoney.of(d.price().shippingDiscount()),
                                OrderMoney.of(d.price().tax()),
                                OrderMoney.of(d.price().regulatoryFee()),
                                OrderMoney.of(d.price().payAmount())),
                d.paymentMethodBrief(),
                d.payDeadline(),
                d.createdAt(),
                d.paidAt(),
                d.closeReason() == null ? null : d.closeReason().name(),
                d.actions().stream()
                        .map(a -> new OrderAction(a.code(), a.enabled(), a.reason()))
                        .toList());
    }

    static OrderReceiver receiver(ReceiverSnapshot r, boolean plain) {
        if (r == null) {
            return null;
        }
        String address = (r.line1() == null ? "" : r.line1())
                + (r.line2() == null || r.line2().isBlank() ? "" : ", " + r.line2())
                + (r.city() == null ? "" : ", " + r.city());
        if (plain) {
            return new OrderReceiver(r.name(), r.phone(), r.email(), address, r.state(), r.zip());
        }
        return new OrderReceiver(
                PiiMasker.maskName(r.name()),
                PiiMasker.maskPhone(r.phone()),
                PiiMasker.maskEmail(r.email()),
                "***",
                r.state(),
                r.zip() == null || r.zip().length() < 3 ? "***" : r.zip().substring(0, 3) + "**");
    }

    @Operation(summary = "子单状态日志")
    @GetMapping("/orders/{orderNo}/logs")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    List<OrderLogItem> logs(@PathVariable String orderNo) {
        return ops.logs(orderNo).stream()
                .map(l -> new OrderLogItem(
                        l.event(),
                        l.from() == null ? null : l.from().name(),
                        l.to() == null ? null : l.to().name(),
                        l.operatorType().name(),
                        l.operatorId() == null ? null : String.valueOf(l.operatorId()),
                        l.remark(),
                        l.at()))
                .toList();
    }

    @Operation(summary = "限购规则列表（商品编辑页按 OFFER 查询）")
    @GetMapping("/purchase-limits")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    List<LimitItem> limits(
            @RequestParam(required = false) String scope, @RequestParam(required = false) String scopeId) {
        LimitScope s = scope == null || scope.isBlank() ? null : limitScope(scope);
        return limits.list(SELLER, s, scopeId == null || scopeId.isBlank() ? null : id(scopeId)).stream()
                .map(v -> new LimitItem(
                        String.valueOf(v.id()),
                        v.scope().name(),
                        String.valueOf(v.scopeId()),
                        qty(v.perOrderMax()),
                        qty(v.perBuyerMax()),
                        v.window() == null ? null : v.window().name(),
                        v.hot(),
                        v.status()))
                .toList();
    }

    @Operation(summary = "新建或修改限购规则（写审计；Idempotency-Key 防重试重复建规则）")
    @PostMapping("/purchase-limits")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    LimitIdResponse saveLimit(
            @RequestBody LimitRequest req,
            @org.springframework.web.bind.annotation.RequestHeader(value = "Idempotency-Key", required = false)
                    String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "purchase-limit.save",
                idempotencyKey,
                req,
                LimitIdResponse.class,
                () -> saveLimitNow(req, p));
    }

    private LimitIdResponse saveLimitNow(LimitRequest req, SessionPrincipal p) {
        LimitScope scope = limitScope(req.scope());
        LimitWindow window;
        try {
            window = req.window() == null || req.window().isBlank() ? null : LimitWindow.valueOf(req.window());
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Window is invalid.");
        }
        Set<com.yuanyuan.trade.api.CountDimension> dims = req.dimensions() == null
                ? Set.of()
                : req.dimensions().stream()
                        .map(d -> {
                            try {
                                return com.yuanyuan.trade.api.CountDimension.valueOf(d);
                            } catch (IllegalArgumentException e) {
                                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Dimension is invalid.");
                            }
                        })
                        .collect(Collectors.toSet());
        long id = limits.save(new PurchaseLimitApi.PurchaseLimitCommand(
                req.id() == null || req.id().isBlank() ? null : id(req.id()),
                SELLER,
                p.accountId(),
                scope,
                scope == LimitScope.GLOBAL ? 0 : id(req.scopeId()),
                quantity(req.perOrderMax()),
                quantity(req.perBuyerMax()),
                window,
                dims,
                Boolean.TRUE.equals(req.refundReturns()),
                Boolean.TRUE.equals(req.hot()),
                req.startAt(),
                req.endAt(),
                req.priority() == null ? 0 : req.priority()));
        return new LimitIdResponse(String.valueOf(id));
    }

    private static OrderStatus status(String s) {
        try {
            return OrderStatus.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Status is invalid.");
        }
    }

    private static LimitScope limitScope(String s) {
        try {
            return LimitScope.valueOf(s);
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Scope is invalid.");
        }
    }

    private static Quantity quantity(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new Quantity(new BigDecimal(s.trim()));
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Quantity is invalid.");
        }
    }

    private static String qty(Quantity q) {
        return q == null ? null : q.toString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Id is invalid.");
        }
    }
}
