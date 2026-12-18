package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.CartAction;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.PurchaseLimitApi;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.web.buyer.analytics.FunnelRecorder;
import com.yuanyuan.web.buyer.page.CartPageAssembler;
import com.yuanyuan.web.buyer.page.ComponentProvider;
import com.yuanyuan.web.buyer.page.PageSupport;
import com.yuanyuan.web.buyer.page.PageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 购物车（买家端“购物车”；系统交互 §4.0）：登录与游客共用，游客令牌在 Cookie SHOP_CART；返回购物车页组件树（CART）。
 * 加购只校验，不占库存；限购展示 /purchase-limits 供详情页与购物车数量上限。
 */
@Tag(name = "buyer-cart")
@RestController
@RequestMapping("/api/buyer/v1")
class CartController {

    private final CartApi carts;
    private final PurchaseLimitApi limits;
    private final CartPageAssembler pages;
    private final TradeWeb web;

    private final BuyerIdempotency idempotency;
    private final FunnelRecorder funnel;

    CartController(
            CartApi carts,
            PurchaseLimitApi limits,
            CartPageAssembler pages,
            TradeWeb web,
            BuyerIdempotency idempotency,
            FunnelRecorder funnel) {
        this.carts = carts;
        this.limits = limits;
        this.pages = pages;
        this.web = web;
        this.idempotency = idempotency;
        this.funnel = funnel;
    }

    record CountResponse(int count) {}

    record SpecOptionResponse(
            String offerId,
            List<String> saleAttrs,
            Map<String, Object> effectivePrice,
            boolean inStock,
            String maxPurchasable,
            boolean selectable,
            String unselectableReason) {}

    record SpecOptionsResponse(String lineKey, String productFamilyId, List<SpecOptionResponse> options) {}

    record LimitResponse(String offerId, String perOrderMax, String perBuyerMax, String remaining) {}

    @Operation(summary = "购物车（按店铺分组、失效行、合计）；游客没有令牌时返回空购物车")
    @GetMapping("/cart")
    PageView list(HttpServletRequest http, HttpServletResponse res) {
        Optional<CartApi.CartOwner> owner = web.owner(http, res, false);
        CartApi.CartResult r = owner.map(carts::list).orElseGet(CartController::empty);
        return pages.assemble(r, ctx(owner));
    }

    @Operation(summary = "购物车角标（件数：各行数量合计）")
    @GetMapping("/cart/count")
    CountResponse count(HttpServletRequest http, HttpServletResponse res) {
        return new CountResponse(web.owner(http, res, false).map(carts::count).orElse(0));
    }

    @Operation(summary = "加入购物车（同 offer 合并数量；超可售量或限购按上限加入并提示；Idempotency-Key 防重试重复加量）")
    @PostMapping("/cart/items")
    PageView add(
            @RequestBody TradeRequests.AddCartItemRequest req,
            @org.springframework.web.bind.annotation.RequestHeader(value = "Idempotency-Key", required = false)
                    String idempotencyKey,
            HttpServletRequest http,
            HttpServletResponse res) {
        if (req == null || req.offerId() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.chooseAnItem"));
        }
        CartApi.CartOwner owner = web.owner(http, res, true).orElseThrow();
        String caller = owner.userId() != null
                ? "buyer:" + owner.userId()
                : "guest:"
                        + com.yuanyuan.common.crypto.Hashes.sha256Hex(owner.guestCartToken())
                                .substring(0, 32);
        return idempotency.run(caller, "cart.add", idempotencyKey, req, PageView.class, () -> addNow(http, owner, req));
    }

    private PageView addNow(HttpServletRequest http, CartApi.CartOwner owner, TradeRequests.AddCartItemRequest req) {
        CartApi.CartResult r = carts.add(
                owner,
                new CartApi.AddCartItemCommand(
                        TradeRequests.id(req.offerId(), "offerId"),
                        null,
                        TradeRequests.ids(req.serviceOfferIds(), "serviceOfferIds"),
                        req.quantity() == null ? Quantity.ONE : TradeRequests.quantity(req.quantity()),
                        req.extAttrs() == null ? Map.of() : req.extAttrs()));
        if (owner.userId() == null) {
            guestCartItemAdded(http, r, req);
        }
        return pages.assemble(r, ctx(Optional.of(owner)));
    }

    /**
     * 游客加购的漏斗事件（平台 SPI K2 待定 K2-2：交易的 CartItemAdded 只发给登录买家，游客由这里补记）：与监听器同口径，cart_amount 为本次加购行金额
     * （当前价 × 本次数量）。只写分析模块的发件箱，失败不影响加购。
     */
    private void guestCartItemAdded(
            HttpServletRequest http, CartApi.CartResult r, TradeRequests.AddCartItemRequest req) {
        try {
            long offerId = TradeRequests.id(req.offerId(), "offerId");
            Quantity qty = req.quantity() == null ? Quantity.ONE : TradeRequests.quantity(req.quantity());
            CartApi.CartLineView line = r.groups() == null
                    ? null
                    : r.groups().stream()
                            .flatMap(g -> g.lines() == null ? java.util.stream.Stream.empty() : g.lines().stream())
                            .filter(l -> l.offerId() == offerId)
                            .findFirst()
                            .orElse(null);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("offer_id", offerId);
            p.put("quantity", qty.value());
            if (line != null) {
                p.put("product_id", line.productId());
                if (line.currentPrice() != null) {
                    p.put("cart_amount", line.currentPrice().amount().multiply(qty.value()));
                }
            }
            funnel.record(http, "cart_item_added", p, null);
        } catch (RuntimeException e) {
            // 漏斗记录不影响加购
        }
    }

    @Operation(summary = "购物车操作列表（勾选、改数量、换规格、删除、清理失效、留言等，同批原子；版本不一致按最新数据执行）")
    @PostMapping("/cart/actions")
    PageView actions(@RequestBody TradeRequests.ActionsRequest req, HttpServletRequest http, HttpServletResponse res) {
        CartApi.CartOwner owner = web.owner(http, res, true).orElseThrow();
        List<CartAction> actions = new ArrayList<>();
        for (TradeRequests.ActionRequest a :
                req.actions() == null ? List.<TradeRequests.ActionRequest>of() : req.actions()) {
            actions.add(TradeRequests.cart(a));
        }
        CartApi.CartResult r = carts.applyActions(
                owner,
                new CartApi.CartActionsCommand(
                        req.expectVersion() == null ? 0 : req.expectVersion(),
                        actions,
                        req.requestSeq() == null ? 0 : req.requestSeq()));
        return pages.assemble(r, ctx(Optional.of(owner)));
    }

    @Operation(summary = "换规格候选：同款其他规格的价格、库存与可选状态")
    @GetMapping("/cart/lines/{lineKey}/spec-options")
    SpecOptionsResponse specOptions(@PathVariable String lineKey, HttpServletRequest http, HttpServletResponse res) {
        CartApi.CartOwner owner = web.owner(http, res, false)
                .orElseThrow(() -> new BizException(com.yuanyuan.trade.api.TradeError.TRADE_CART_LINE_NOT_FOUND));
        CartApi.SpecOptionsView v = carts.specOptions(owner, lineKey);
        return new SpecOptionsResponse(
                v.lineKey(),
                String.valueOf(v.productFamilyId()),
                v.options().stream()
                        .map(o -> new SpecOptionResponse(
                                String.valueOf(o.offerId()),
                                o.saleAttrs().stream().map(SaleAttr::value).toList(),
                                PageSupport.money(o.effectivePrice()),
                                o.inStock(),
                                PageSupport.qty(o.maxPurchasable()),
                                o.selectable(),
                                o.unselectableReason()))
                        .toList());
    }

    @Operation(summary = "限购展示：每人限购与还可买数量（详情页与购物车）")
    @GetMapping("/purchase-limits")
    List<LimitResponse> purchaseLimits(@RequestParam List<String> offerIds, HttpServletRequest http) {
        if (offerIds.size() > 50) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tooManyItems"));
        }
        Map<Long, PurchaseLimitApi.LimitView> m = limits.getLimitView(
                offerIds.stream().map(s -> TradeRequests.id(s, "offerIds")).toList(), TradeWeb.buyerId(http));
        return m.values().stream()
                .map(v -> new LimitResponse(
                        String.valueOf(v.offerId()),
                        PageSupport.qty(v.perOrderMax()),
                        PageSupport.qty(v.perBuyerMax()),
                        PageSupport.qty(v.remaining())))
                .toList();
    }

    private static ComponentProvider.PageContext ctx(Optional<CartApi.CartOwner> owner) {
        return new ComponentProvider.PageContext(
                owner.map(CartApi.CartOwner::userId).orElse(null),
                ShopMessages.currentLocale().toLanguageTag(),
                Map.of());
    }

    private static CartApi.CartResult empty() {
        Money zero = Money.zero(SiteContext.currency());
        return new CartApi.CartResult(
                0,
                0,
                List.of(),
                List.of(),
                new CartApi.CartSummary(0, zero, zero, zero, zero, zero),
                List.of(),
                new LinkedHashMap<>(),
                new LinkedHashMap<>(),
                List.of());
    }
}
