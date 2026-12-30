package com.yuanyuan.web.admin.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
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
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.BuyerAdminApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private final AuditApi audit;

    private final BuyerAdminApi buyers;

    OrderAdminController(
            OpsOrderApi ops,
            PurchaseLimitApi limits,
            AdminIdempotency idempotency,
            AuditApi audit,
            BuyerAdminApi buyers) {
        this.buyers = buyers;
        this.ops = ops;
        this.limits = limits;
        this.idempotency = idempotency;
        this.audit = audit;
    }

    record OrderMoney(String amount, String currency) {
        static OrderMoney of(Money m) {
            return m == null
                    ? null
                    : new OrderMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /**
     * @param buyerId 下单买家 id
     * @param buyerNickname 买家昵称（其中的邮箱、电话已掩码）；没有填时为空
     * @param buyerAvatarUrl 买家头像地址；没有时为空
     */
    record OrderRow(
            String orderNo,
            String parentOrderNo,
            String status,
            String buyerMasked,
            int itemCount,
            OrderMoney payAmount,
            Instant createdAt,
            Instant paidAt,
            String bizCode,
            String itemSummary,
            List<String> tags,
            String sellerId,
            String buyerId,
            String buyerNickname,
            String buyerAvatarUrl) {}

    /**
     * @param buyerUserId 按买家邮箱查询时解析出的买家 id（导出 CSV 用它，完整邮箱不进 URL）；没有按邮箱查询或没有该买家时为空
     */
    record OrderPage(List<OrderRow> items, long total, int page, int size, String buyerUserId) {}

    /**
     * 订单查询（请求体版，后台验收 2026-12-18 D3）：买家邮箱属于个人信息，放请求体、精确匹配（经用户模块解析为买家 id，只覆盖注册买家）。
     *
     * @param product 商品：纯数字为 offerId / productId，否则按商品标题包含
     * @param tag 订单标编码，如 plat.test（测试单）
     * @param sellerId 只看某个商家；空为全部商家
     */
    record OrderSearchRequest(
            String orderNo,
            String parentOrderNo,
            String userId,
            String buyerEmail,
            List<String> statuses,
            Instant createdFrom,
            Instant createdTo,
            String product,
            Integer page,
            Integer size,
            String tag,
            String sellerId) {}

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
            List<OrderAction> actions,
            String subText,
            List<TimelineItem> timeline,
            String bizCode) {}

    record TimelineItem(String label, Instant at) {}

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

    @Operation(summary = "订单查询（订单号、父单号、买家 id、状态、创建时间、商品）")
    @GetMapping("/orders")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    OrderPage search(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String parentOrderNo,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(required = false) String product,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query(
                new OrderSearchRequest(
                        orderNo,
                        parentOrderNo,
                        userId,
                        null,
                        statuses,
                        createdFrom,
                        createdTo,
                        product,
                        page,
                        size,
                        null,
                        null),
                null);
    }

    @Operation(summary = "订单查询（请求体，可按买家邮箱精确查询）")
    @PostMapping("/orders/search")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    OrderPage searchByBody(@RequestBody OrderSearchRequest req) {
        String email = blank(req.buyerEmail());
        if (email == null) {
            return query(req, null);
        }
        List<BuyerAdminApi.BuyerAdminView> hit = buyers.search(
                        new BuyerAdminApi.BuyerSearchQuery(email.toLowerCase(java.util.Locale.ROOT), null, null),
                        new PageQuery(1, 1))
                .items();
        int page = req.page() == null ? 1 : req.page();
        int size = req.size() == null ? 20 : req.size();
        if (hit.isEmpty()) {
            return new OrderPage(List.of(), 0, page, size, null);
        }
        long buyer = hit.get(0).userId();
        if (blank(req.userId()) != null && id(req.userId()) != buyer) {
            return new OrderPage(List.of(), 0, page, size, String.valueOf(buyer));
        }
        return query(req, buyer);
    }

    private static String nickname(BuyerAdminApi.BuyerBrief b) {
        return b == null ? null : b.nickname();
    }

    private static String avatarUrl(BuyerAdminApi.BuyerBrief b) {
        return b == null ? null : b.avatarUrl();
    }

    private OrderPage query(OrderSearchRequest req, Long buyerFromEmail) {
        Set<OrderStatus> st = req.statuses() == null || req.statuses().isEmpty()
                ? Set.of()
                : req.statuses().stream()
                        .map(OrderAdminController::status)
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(OrderStatus.class)));
        Long user = buyerFromEmail != null
                ? buyerFromEmail
                : req.userId() == null || req.userId().isBlank() ? null : id(req.userId());
        PageResult<SellerOrderRowView> r = ops.search(new OpsOrderApi.OpsOrderQuery(
                blank(req.orderNo()),
                blank(req.parentOrderNo()),
                user,
                null,
                st,
                req.createdFrom(),
                req.createdTo(),
                new PageQuery(req.page() == null ? 1 : req.page(), req.size() == null ? 20 : req.size()),
                blank(req.product()),
                blank(req.tag()),
                blank(req.sellerId()) == null ? null : id(req.sellerId())));
        Map<Long, BuyerAdminApi.BuyerBrief> briefs =
                buyers.briefs(r.items().stream().map(SellerOrderRowView::userId).collect(Collectors.toSet()));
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
                                o.paidAt(),
                                o.bizCode(),
                                o.itemSummary(),
                                o.tags(),
                                String.valueOf(o.sellerId()),
                                String.valueOf(o.userId()),
                                nickname(briefs.get(o.userId())),
                                avatarUrl(briefs.get(o.userId()))))
                        .toList(),
                r.total(),
                r.page(),
                r.size(),
                buyerFromEmail == null ? null : String.valueOf(buyerFromEmail));
    }

    @Operation(summary = "订单详情（收货人默认脱敏，持有 user:read 显示明文）")
    @GetMapping("/orders/{orderNo}")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    OrderDetail detail(@PathVariable String orderNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        OrderDetailView d = ops.detail(orderNo);
        boolean plain = p.hasPermission(Permissions.USER_READ);
        if (plain && d.receiver() != null) {
            // 查看未脱敏的收货人信息留痕（cn-#65：隐私政策“查看完整个人信息会留下记录”）
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    p.accountId(),
                    null,
                    "trade:order:pii:view",
                    "ORDER",
                    d.orderNo(),
                    Map.of(),
                    null,
                    http.getRemoteAddr()));
        }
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
                        .toList(),
                d.subText(),
                d.timeline() == null
                        ? List.of()
                        : d.timeline().stream()
                                .map(t -> new TimelineItem(t.label(), t.at()))
                                .toList(),
                d.bizCode());
    }

    /**
     * 收货地址一行（不含收货人）：中国地址按“省 市 区 详细地址”（直辖市省市同名只写一次，与买家站一致，cn-#43）；
     * 美国地址 “line1, line2, City”（州与邮编另有字段）。
     */
    static String address(ReceiverSnapshot r) {
        if ("CN".equals(r.country())) {
            List<String> parts = new ArrayList<>();
            for (String s : new String[] {
                r.state(), Objects.equals(r.city(), r.state()) ? null : r.city(), r.district(), r.line1(), r.line2()
            }) {
                if (s != null && !s.isBlank()) {
                    parts.add(s.trim());
                }
            }
            return String.join(" ", parts);
        }
        return (r.line1() == null ? "" : r.line1())
                + (r.line2() == null || r.line2().isBlank() ? "" : ", " + r.line2())
                + (r.city() == null ? "" : ", " + r.city())
                + (r.district() == null ? "" : ", " + r.district());
    }

    static OrderReceiver receiver(ReceiverSnapshot r, boolean plain) {
        if (r == null) {
            return null;
        }
        String address = address(r);
        if (plain) {
            return new OrderReceiver(r.name(), r.phone(), r.email(), address, r.state(), r.zip());
        }
        return new OrderReceiver(
                // 中国站买家只有手机号、收货快照没有邮箱（cn-trial 走查：原来无 user:read 的员工打开详情 500）
                r.name() == null ? null : PiiMasker.maskName(r.name()),
                r.phone() == null ? null : PiiMasker.maskPhone(r.phone()),
                r.email() == null ? null : PiiMasker.maskEmail(r.email()),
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

    // ---------------------------------------------------------------- 迭代 3 运营操作（trade:order:operate；按钮可用性来自详情
    // actions，执行再判定）

    record ReasonRequest(String reason) {}

    record PostponeRequest(Integer days, String reason) {}

    /** 运营录入的新收件信息（明文个人信息，只用于改地址）。 */
    record ReceiverRequest(
            String name,
            String phone,
            String email,
            String line1,
            String line2,
            String city,
            String state,
            String zip) {
        @Override
        public String toString() {
            return "ReceiverRequest[state=" + state + "]";
        }
    }

    record AddressChangePreviewRequest(ReceiverRequest receiver) {}

    record AddressChangeRequest(ReceiverRequest receiver, Integer expectedVersion, String reason) {}

    record FeeDiffJson(String orderNo, OrderMoney freightDiff, OrderMoney taxDiff) {}

    record AddressChangePreviewJson(
            boolean modifiable,
            String reasonCode,
            List<FeeDiffJson> diffs,
            OrderMoney refundAmount,
            String newLatestDelivery,
            int addressVersion,
            int remainingChanges) {}

    record AddressChangeResultJson(String changeNo, int addressVersion, OrderMoney refundAmount, String refundNo) {}

    @Operation(summary = "强制关单（仅待支付，先 tryClose；原因必填，写审计）")
    @PostMapping("/orders/{orderNo}/force-close")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void forceClose(@PathVariable String orderNo, @RequestBody ReasonRequest req, HttpServletRequest http) {
        ops.forceClose(Auth.admin(http).accountId(), orderNo, req == null ? null : req.reason());
    }

    @Operation(summary = "客服代取消（已付款未出库，同买家申请取消；交给售后拦截后退款）")
    @PostMapping("/orders/{orderNo}/cancel")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void cancelByOps(@PathVariable String orderNo, @RequestBody ReasonRequest req, HttpServletRequest http) {
        ops.cancelByOps(Auth.admin(http).accountId(), orderNo, req == null ? null : req.reason());
    }

    @Operation(summary = "代为完成（已发货且无暂停原因；complete_type = OPS）")
    @PostMapping("/orders/{orderNo}/complete")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void completeByOps(@PathVariable String orderNo, @RequestBody ReasonRequest req, HttpServletRequest http) {
        ops.completeByOps(Auth.admin(http).accountId(), orderNo, req == null ? null : req.reason());
    }

    @Operation(summary = "延后自动完成（1–30 天，物流异常时使用）")
    @PostMapping("/orders/{orderNo}/postpone-completion")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void postponeCompletion(@PathVariable String orderNo, @RequestBody PostponeRequest req, HttpServletRequest http) {
        int days = req == null || req.days() == null ? 0 : req.days();
        ops.postponeCompletion(
                Auth.admin(http).accountId(),
                orderNo,
                java.time.Duration.ofDays(days),
                req == null ? null : req.reason());
    }

    @Operation(summary = "代改地址试算（父单维度：是否可改、按子单费用差额、应退差额、新的预计送达与当前地址版本）")
    @PostMapping("/orders/parents/{parentOrderNo}/address-change/preview")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    AddressChangePreviewJson previewAddressChange(
            @PathVariable String parentOrderNo, @RequestBody AddressChangePreviewRequest req) {
        return preview(ops.previewAddressChangeByOps(parentOrderNo, receiverOf(req == null ? null : req.receiver())));
    }

    @Operation(summary = "代改地址（规则同买家自助；原因必填，写审计；差额自动退款，结果异步；Idempotency-Key 幂等）")
    @PostMapping("/orders/parents/{parentOrderNo}/address-change")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    AddressChangeResultJson changeAddress(
            @PathVariable String parentOrderNo,
            @RequestBody AddressChangeRequest req,
            @org.springframework.web.bind.annotation.RequestHeader(value = "Idempotency-Key", required = false)
                    String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req == null || req.expectedVersion() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.expectedVersionIsRequired"));
        }
        String requestId = idempotencyKey == null || idempotencyKey.isBlank()
                ? java.util.UUID.randomUUID().toString()
                : idempotencyKey.trim();
        com.yuanyuan.trade.api.BuyerOrderApi.AddressChangeResult r =
                ops.changeAddressByOps(new OpsOrderApi.ChangeAddressByOpsCommand(
                        "admin:" + p.accountId() + ":" + requestId,
                        p.accountId(),
                        parentOrderNo,
                        receiverOf(req.receiver()),
                        req.expectedVersion(),
                        req.reason()));
        return new AddressChangeResultJson(
                r.changeNo(), r.addressVersion(), OrderMoney.of(r.refundAmount()), r.refundNo());
    }

    static AddressChangePreviewJson preview(com.yuanyuan.trade.api.BuyerOrderApi.AddressChangePreview v) {
        return new AddressChangePreviewJson(
                v.modifiable(),
                v.reasonCode(),
                v.diffs().stream()
                        .map(d -> new FeeDiffJson(
                                d.orderNo(), OrderMoney.of(d.freightDiff()), OrderMoney.of(d.taxDiff())))
                        .toList(),
                OrderMoney.of(v.refundAmount()),
                v.newLatestDelivery() == null ? null : v.newLatestDelivery().toString(),
                v.addressVersion(),
                v.remainingChanges());
    }

    private static ReceiverSnapshot receiverOf(ReceiverRequest r) {
        if (r == null || blank(r.line1()) == null || blank(r.state()) == null || blank(r.zip()) == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.addressIsIncomplete"));
        }
        return new ReceiverSnapshot(
                r.name(),
                r.phone(),
                r.email(),
                r.line1(),
                r.line2(),
                r.city(),
                r.state().trim().toUpperCase(java.util.Locale.ROOT),
                r.zip().trim(),
                SiteContext.country(), // 站点国家（变更 iteration-5 #836）：原来写死 US，中国站代改地址会存成美国地址
                false,
                false,
                false,
                null,
                null);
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.windowIsInvalid"));
        }
        Set<com.yuanyuan.trade.api.CountDimension> dims = req.dimensions() == null
                ? Set.of()
                : req.dimensions().stream()
                        .map(d -> {
                            try {
                                return com.yuanyuan.trade.api.CountDimension.valueOf(d);
                            } catch (IllegalArgumentException e) {
                                throw new BizException(
                                        CommonError.COMMON_INVALID_ARGUMENT,
                                        MessageText.variant(
                                                CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.dimensionIsInvalid"));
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

    static OrderStatus status(String s) {
        try {
            return OrderStatus.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.statusIsInvalid"));
        }
    }

    private static LimitScope limitScope(String s) {
        try {
            return LimitScope.valueOf(s);
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.scopeIsInvalid"));
        }
    }

    private static Quantity quantity(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new Quantity(new BigDecimal(s.trim()));
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.quantityIsInvalid"));
        }
    }

    private static String qty(Quantity q) {
        return q == null ? null : q.toString();
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.idIsInvalid"));
        }
    }
}
