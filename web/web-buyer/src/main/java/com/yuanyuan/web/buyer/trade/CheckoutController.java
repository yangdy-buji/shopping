package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.growth.api.GroupSaleApi;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.web.buyer.analytics.AnonymousVisitor;
import com.yuanyuan.web.buyer.analytics.FunnelRecorder;
import com.yuanyuan.web.buyer.page.CheckoutPageAssembler;
import com.yuanyuan.web.buyer.page.ComponentProvider;
import com.yuanyuan.web.buyer.page.PageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 结算页（专题“结算页与购物车组件化协议”§4.1）：会话 + 操作列表 + 提交，返回结算页组件树（CHECKOUT）。结算前必须登录（不支持游客下单）；
 * 带游客购物车令牌访问时先合并。提交即付款，资金链路由交易 CheckoutApplicationService 编排，这里只转发。
 * 版本冲突与价格变化的错误详情中 latest 为最新组件树。
 */
@Tag(name = "buyer-checkout")
@RestController
@RequestMapping("/api/buyer/v1/checkout")
@BuyerOnly
class CheckoutController {

    private static final Logger log = LoggerFactory.getLogger(CheckoutController.class);

    private final CheckoutApi checkout;
    private final CheckoutPageAssembler pages;
    private final TradeWeb web;
    private final FunnelRecorder funnel;
    private final com.yuanyuan.web.buyer.auth.WechatPayer wechatPayer;
    private final GroupSaleApi groupSales;

    CheckoutController(
            CheckoutApi checkout,
            CheckoutPageAssembler pages,
            TradeWeb web,
            FunnelRecorder funnel,
            com.yuanyuan.web.buyer.auth.WechatPayer wechatPayer,
            GroupSaleApi groupSales) {
        this.groupSales = groupSales;
        this.wechatPayer = wechatPayer;
        this.checkout = checkout;
        this.pages = pages;
        this.web = web;
        this.funnel = funnel;
    }

    @Operation(summary = "创建结算会话（FROM_CART 带勾选的购物车行，BUY_NOW 带商品与数量）并首算")
    @PostMapping("/sessions")
    PageView create(
            @RequestBody TradeRequests.CreateSessionRequest req, HttpServletRequest http, HttpServletResponse res) {
        long userId = Auth.buyer(http).accountId();
        web.owner(http, res, false);
        CheckoutSource source;
        try {
            source = CheckoutSource.valueOf(req.source());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.checkoutSourceIsInvalid"));
        }
        List<Long> cartItemIds = req.cartItemIds() == null
                ? List.of()
                : req.cartItemIds().stream()
                        .map(s -> TradeRequests.id(s, "cartItemIds"))
                        .toList();
        List<CheckoutApi.BuyNowLine> buyNow = req.buyNowLines() == null
                ? List.of()
                : req.buyNowLines().stream()
                        .map(b -> new CheckoutApi.BuyNowLine(
                                TradeRequests.id(b.offerId(), "offerId"),
                                null,
                                TradeRequests.ids(b.serviceOfferIds(), "serviceOfferIds"),
                                TradeRequests.quantity(b.quantity() == null ? "1" : b.quantity()),
                                Map.of()))
                        .toList();
        return page(
                http,
                userId,
                r -> {
                    checkoutStarted(http, r);
                    shippingInfoAdded(http, r);
                },
                () -> checkout.createSession(new CheckoutApi.CreateSessionCommand(
                        userId,
                        source,
                        cartItemIds,
                        buyNow,
                        req.reorderNo(),
                        TradeRequests.optionalId(req.addressId(), "addressId"),
                        TradeWeb.deviceId(http),
                        http.getRemoteAddr())));
    }

    @Operation(summary = "刷新结算页：按会话输入与最新价格、库存重算（过期 CHECKOUT_SESSION_EXPIRED，details.source）")
    @GetMapping("/sessions/{sid}")
    PageView get(@PathVariable String sid, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        return page(http, userId, r -> {}, () -> checkout.getSession(userId, sid));
    }

    @Operation(summary = "结算页操作列表（同批原子；版本不一致 CHECKOUT_VERSION_CONFLICT，details.latest 为最新组件树）")
    @PostMapping("/sessions/{sid}/actions")
    PageView actions(@PathVariable String sid, @RequestBody TradeRequests.ActionsRequest req, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        List<CheckoutAction> actions = new ArrayList<>();
        for (TradeRequests.ActionRequest a :
                req.actions() == null ? List.<TradeRequests.ActionRequest>of() : req.actions()) {
            actions.add(TradeRequests.checkout(a));
        }
        boolean addressChanged = actions.stream().anyMatch(a -> "SET_ADDRESS".equals(a.type()));
        return page(
                http,
                userId,
                r -> {
                    if (addressChanged) {
                        shippingInfoAdded(http, r);
                    }
                },
                () -> checkout.applyActions(new CheckoutApi.ApplyActionsCommand(
                        userId,
                        sid,
                        req.expectVersion() == null ? -1 : req.expectVersion(),
                        actions,
                        req.requestSeq() == null ? 0 : req.requestSeq(),
                        TradeWeb.deviceId(http),
                        http.getRemoteAddr())));
    }

    @Operation(summary = "提交订单并付款（幂等键 submitToken；价格变化 TRADE_PRICE_CHANGED，details.latest 为最新组件树）")
    @PostMapping("/sessions/{sid}/submit")
    OrderResponses.SubmitResponse submit(
            @PathVariable String sid, @RequestBody TradeRequests.SubmitRequest req, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        try {
            requireGroupSaleMode(req.groupSaleCode(), userId, sid);
            CheckoutApi.SubmitOrderView placed = checkout.submit(new CheckoutApi.SubmitOrderCommand(
                    userId,
                    sid,
                    req.expectVersion() == null ? -1 : req.expectVersion(),
                    req.submitToken(),
                    TradeRequests.money(req.expectedPayAmount()),
                    req.acceptedTermsVersions() == null ? List.of() : req.acceptedTermsVersions(),
                    req.captchaToken(),
                    Boolean.TRUE.equals(req.marketingSmsOptIn()),
                    req.paymentMethod() == null
                            ? null
                            : wechatPayer.enrich(req.paymentMethod().toConfirmation(), userId, http),
                    TradeWeb.deviceId(http),
                    http.getRemoteAddr(),
                    http.getSession(false) == null
                            ? null
                            : http.getSession(false).getId(),
                    // 匿名访客 id 随订单保存，供订单归因（平台 SPI K1，评审页 B10）
                    AnonymousVisitor.of(http)));
            // 漏斗 order_submitted 由 OrderCreated 监听器记；OrderCreated 不带支付方式，这里按父单号记下（平台 SPI K2）
            if (placed != null) {
                funnel.paymentMethod(placed.parentOrderNo(), paymentMethod(req, placed.payAmount()));
                attributeGroupSale(req.groupSaleCode(), placed);
            }
            return OrderResponses.SubmitResponse.of(placed);
        } catch (BizException e) {
            checkoutError(http, e);
            throw web.withPage(e, userId);
        }
    }

    /** 从群选页来的单按卖家开放的配送方式检查（cn-#169）；会话已提交过的不查，照常返回第一次的结果。 */
    private void requireGroupSaleMode(String code, long userId, String sid) {
        if (code == null || code.isBlank()) {
            return;
        }
        checkout.fulfillMode(userId, sid)
                .ifPresent(mode -> groupSales.requireDeliveryMode(
                        code.strip(),
                        CheckoutAction.SetFulfillMode.PICKUP.equals(mode)
                                ? GroupSaleApi.PICKUP
                                : CheckoutAction.SetFulfillMode.INSTANT.equals(mode)
                                        ? GroupSaleApi.INSTANT
                                        : GroupSaleApi.EXPRESS));
    }

    /** 从群选页来的订单归到群（cn-#168）；只影响统计，失败不影响下单。 */
    private void attributeGroupSale(String code, CheckoutApi.SubmitOrderView placed) {
        if (code == null || code.isBlank()) {
            return;
        }
        try {
            groupSales.attributeOrders(code.strip(), placed.parentOrderNo(), placed.orderNos());
        } catch (RuntimeException e) {
            log.warn("group sale attribution failed: {}", e.getClass().getSimpleName());
        }
    }

    /** @param submitToken 当前结算页的提交令牌（PayPal 订单金额取它的 CONFIRM 快照应付） */
    record PayPalOrderRequest(String submitToken) {}

    /**
     * @param orderId PayPal 订单号：PayPal JS SDK 的 createOrder 返回它；买家批准后作为 paymentMethod.confirmationRef（methodType = PAYPAL）提交
     * @param approveUrl 模拟环境（paypal-mock）的批准页，前端在弹窗打开；真实环境由 JS SDK 处理，忽略
     */
    record PayPalOrderResponse(String provider, String orderId, String approveUrl, OrderResponses.TradeMoney amount) {
        static PayPalOrderResponse of(CheckoutApi.WalletOrderView v) {
            return new PayPalOrderResponse(
                    v.provider(), v.orderId(), v.approveUrl(), OrderResponses.TradeMoney.of(v.amount()));
        }
    }

    @Operation(
            operationId = "checkoutPayPalOrder",
            summary = "PayPal 按钮：按当前 submitToken 的应付金额建 PayPal 订单（落单前；同一 token 幂等）")
    @PostMapping("/sessions/{sid}/paypal-order")
    PayPalOrderResponse paypalOrder(
            @PathVariable String sid, @RequestBody PayPalOrderRequest req, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        return PayPalOrderResponse.of(checkout.createPayPalOrder(userId, sid, req.submitToken()));
    }

    @Operation(summary = "提交超时后轮询：PROCESSING / CREATED / ABORTED")
    @GetMapping("/submit-results/{submitToken}")
    OrderResponses.SubmitResultResponse submitResult(@PathVariable String submitToken, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        CheckoutApi.SubmitResultView v = checkout.getSubmitResult(userId, submitToken);
        return new OrderResponses.SubmitResultResponse(
                v.status(), v.parentOrderNo(), OrderResponses.SubmitResponse.of(v.order()), v.abortReason());
    }

    private PageView page(
            HttpServletRequest http,
            long userId,
            Consumer<CheckoutApi.CheckoutResult> onSuccess,
            Supplier<CheckoutApi.CheckoutResult> call) {
        CheckoutApi.CheckoutResult result;
        try {
            result = call.get();
        } catch (BizException e) {
            checkoutError(http, e);
            throw web.withPage(e, userId);
        }
        try {
            onSuccess.accept(result);
        } catch (RuntimeException e) {
            // 漏斗记录不影响结算页
        }
        try {
            return pages.assemble(
                    result,
                    new ComponentProvider.PageContext(
                            userId, ShopMessages.currentLocale().toLanguageTag(), Map.of()));
        } catch (BizException e) {
            throw web.withPage(e, userId);
        }
    }

    // ---------------------------------------------------------------- 漏斗事件（平台 SPI K2，待定 K2-2 方案 B：只写分析模块的发件箱）

    /** checkout_started：结算会话创建成功（每个会话一次）。结算须登录，logged_in 恒为 true。 */
    private void checkoutStarted(HttpServletRequest http, CheckoutApi.CheckoutResult r) {
        BigDecimal items = BigDecimal.ZERO;
        if (r.groups() != null) {
            for (CheckoutApi.SplitGroupView g : r.groups()) {
                if (g.lines() != null) {
                    for (CheckoutApi.CheckoutLineView l : g.lines()) {
                        if (l.parentLineKey() == null && l.quantity() != null) {
                            items = items.add(l.quantity().value());
                        }
                    }
                }
            }
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("item_count", items);
        p.put("amount", amount(r.price() == null ? null : r.price().payAmount()));
        p.put("logged_in", true);
        funnel.record(http, "checkout_started", p, "checkout:" + r.sid());
    }

    /** shipping_info_added：会话上有收货地址（创建时带默认地址或选地址后）；只送州、运费与税，同一会话同一地址只记一次。 */
    private void shippingInfoAdded(HttpServletRequest http, CheckoutApi.CheckoutResult r) {
        if (r.shipTo() == null || r.shipTo().state() == null) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("state", r.shipTo().state().toUpperCase(Locale.ROOT));
        p.put("freight", amount(r.price() == null ? null : r.price().freight()));
        p.put("tax", amount(r.price() == null ? null : r.price().tax()));
        funnel.record(http, "shipping_info_added", p, "shipping:" + r.sid() + ":" + r.addressId());
    }

    private void checkoutError(HttpServletRequest http, BizException e) {
        funnel.record(http, "checkout_error", Map.of("error_code", e.code()), null);
    }

    /** 提交时的支付方式：应付为 0 记 none；否则按买家选的类型（CARD / PAYPAL / 钱包 / 银行账户，其他为 unknown）。 */
    private static String paymentMethod(TradeRequests.SubmitRequest req, Money payAmount) {
        if (payAmount != null && payAmount.amount().signum() == 0) {
            return "none";
        }
        String t = req.paymentMethod() == null || req.paymentMethod().methodType() == null
                ? ""
                : req.paymentMethod().methodType().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "CARD" -> "card";
            case "PAYPAL" -> "paypal";
            case "APPLE_PAY", "GOOGLE_PAY", "WALLET" -> "wallet";
            case "US_BANK_ACCOUNT" -> "bank";
            default -> "unknown";
        };
    }

    private static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }
}
