package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.web.buyer.analytics.AnonymousVisitor;
import com.yuanyuan.web.buyer.page.CheckoutPageAssembler;
import com.yuanyuan.web.buyer.page.ComponentProvider;
import com.yuanyuan.web.buyer.page.PageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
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

    private final CheckoutApi checkout;
    private final CheckoutPageAssembler pages;
    private final TradeWeb web;

    CheckoutController(CheckoutApi checkout, CheckoutPageAssembler pages, TradeWeb web) {
        this.checkout = checkout;
        this.pages = pages;
        this.web = web;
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
                userId,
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
        return page(userId, () -> checkout.getSession(userId, sid));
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
        return page(
                userId,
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
            return OrderResponses.SubmitResponse.of(checkout.submit(new CheckoutApi.SubmitOrderCommand(
                    userId,
                    sid,
                    req.expectVersion() == null ? -1 : req.expectVersion(),
                    req.submitToken(),
                    TradeRequests.money(req.expectedPayAmount()),
                    req.acceptedTermsVersions() == null ? List.of() : req.acceptedTermsVersions(),
                    req.captchaToken(),
                    Boolean.TRUE.equals(req.marketingSmsOptIn()),
                    req.paymentMethod() == null ? null : req.paymentMethod().toConfirmation(),
                    TradeWeb.deviceId(http),
                    http.getRemoteAddr(),
                    http.getSession(false) == null
                            ? null
                            : http.getSession(false).getId(),
                    // 匿名访客 id 随订单保存，供订单归因（平台 SPI K1，评审页 B10）
                    AnonymousVisitor.of(http))));
        } catch (BizException e) {
            throw web.withPage(e, userId);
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

    private PageView page(long userId, Supplier<CheckoutApi.CheckoutResult> call) {
        try {
            return pages.assemble(
                    call.get(),
                    new ComponentProvider.PageContext(
                            userId, ShopMessages.currentLocale().toLanguageTag(), Map.of()));
        } catch (BizException e) {
            throw web.withPage(e, userId);
        }
    }
}
