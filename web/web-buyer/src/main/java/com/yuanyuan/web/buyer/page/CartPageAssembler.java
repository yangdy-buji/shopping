package com.yuanyuan.web.buyer.page;

import static com.yuanyuan.web.buyer.page.PageSupport.LINE;
import static com.yuanyuan.web.buyer.page.PageSupport.actions;
import static com.yuanyuan.web.buyer.page.PageSupport.component;
import static com.yuanyuan.web.buyer.page.PageSupport.lineId;
import static com.yuanyuan.web.buyer.page.PageSupport.money;
import static com.yuanyuan.web.buyer.page.PageSupport.qty;
import static com.yuanyuan.web.buyer.page.PageSupport.shopId;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.SaleAttr;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 购物车页组件树（专题“结算页与购物车组件化协议”§5.2、§6）：按 {@link ComponentProvider}（pageCode = CART）的 order 依次产出组件；
 * 交易的 CartResult 是领域结果，这里只做展示结构，不计算金额；店铺名经商家模块补充。
 */
@Component
public class CartPageAssembler {

    private final List<ComponentProvider<CartApi.CartResult>> providers;
    private final ShopMessages i18n;

    CartPageAssembler(List<ComponentProvider<CartApi.CartResult>> providers, ShopMessages i18n) {
        this.i18n = i18n;
        this.providers = providers.stream()
                .filter(p -> "CART".equals(p.pageCode()))
                .sorted(Comparator.comparingInt(ComponentProvider::order))
                .toList();
    }

    public PageView assemble(CartApi.CartResult r, ComponentProvider.PageContext ctx) {
        Map<String, PageView.Component> components = new LinkedHashMap<>();
        Map<String, List<String>> children = new LinkedHashMap<>();
        List<String> root = new ArrayList<>();
        for (ComponentProvider<CartApi.CartResult> p : providers) {
            if (!p.applies(r, ctx)) {
                continue;
            }
            for (PageView.Component c : p.provide(r, ctx)) {
                components.put(c.id(), c);
                if (c.id().startsWith(LINE)) {
                    String parent = parentOf(r, c.id().substring(LINE.length()));
                    children.computeIfAbsent(parent, k -> new ArrayList<>()).add(c.id());
                } else {
                    root.add(c.id());
                }
            }
        }
        children.put("page", root);
        List<PageView.PageMessage> messages = new ArrayList<>();
        // 调整提示按页面 Locale 解析（cart.adjustment.*，提示文案 I18N 第二阶段 · 交易 iteration-4 #291）；旧式无 key 的原样展示
        Locale locale = ctx.locale() == null ? Locale.US : Locale.forLanguageTag(ctx.locale());
        for (CartApi.CartAdjustment a : r.adjustments()) {
            String text =
                    a.messageKey() == null ? a.message() : i18n.text(a.messageKey(), a.args(), a.message(), locale);
            messages.add(
                    new PageView.PageMessage("INFO", a.code(), text, a.lineKey() == null ? null : lineId(a.lineKey())));
        }
        return new PageView(
                "CART",
                null,
                r.version(),
                r.requestSeq(),
                components,
                new PageView.Hierarchy("page", children),
                messages);
    }

    private static String parentOf(CartApi.CartResult r, String lineKey) {
        for (CartApi.CartShopGroup g : r.groups()) {
            if (g.lines().stream().anyMatch(l -> l.lineKey().equals(lineKey))) {
                return shopId(g.sellerId());
            }
        }
        return "invalid";
    }

    static Map<String, Object> line(CartApi.CartLineView l) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("lineKey", l.lineKey());
        d.put("cartItemId", String.valueOf(l.cartItemId()));
        d.put("offerId", String.valueOf(l.offerId()));
        d.put("productId", String.valueOf(l.productId()));
        d.put("familyId", l.familyId() == null ? null : String.valueOf(l.familyId()));
        d.put("sellerSku", l.sellerSku());
        d.put("title", l.title());
        d.put("image", l.image());
        d.put("saleAttrs", l.saleAttrs().stream().map(SaleAttr::value).toList());
        d.put("extAttrs", l.extAttrs() == null ? Map.of() : l.extAttrs());
        d.put("attrOptions", PageSupport.attrOptions(l.attrOptions()));
        d.put("unresolvedAttrs", l.unresolvedAttrs());
        d.put("quantity", qty(l.quantity()));
        d.put("currentPrice", money(l.currentPrice()));
        d.put("addPrice", money(l.addPrice()));
        // 行小计 = 现价 × 数量（服务行另计）；前端不做金额运算（变更 iteration-5 #810）
        d.put(
                "lineAmount",
                l.currentPrice() == null || l.quantity() == null
                        ? null
                        : money(l.currentPrice().times(l.quantity().value())));
        d.put("priceDropped", l.priceDropped());
        d.put("selected", l.selected());
        d.put("invalidReason", l.invalidReason());
        d.put("maxPurchasable", qty(l.maxPurchasable()));
        // 服务选项（迭代 6 切片 6A）：缩进行展示已选服务，改选经 CHANGE_SERVICES
        d.put(
                "services",
                l.services() == null
                        ? List.of()
                        : l.services().stream()
                                .map(s -> {
                                    Map<String, Object> m = new LinkedHashMap<>();
                                    m.put("serviceOfferId", String.valueOf(s.serviceOfferId()));
                                    m.put("name", s.name());
                                    m.put("mode", s.mode());
                                    m.put("unitPrice", money(s.unitPrice()));
                                    m.put("selected", s.selected());
                                    m.put("requiresSlot", s.requiresSlot());
                                    return m;
                                })
                                .toList());
        return d;
    }

    /**
     * 店铺分组的凑单提示（iteration-4 #331）：有结构化提示时按页面 Locale 解析文案 key，否则用旧的英文字符串。
     * 输出为 [{kind, text, shortfall, promotionId}]，前端展示 text，有 promotionId 时附 “Shop qualifying items” 链接；
     * 旧的英文字符串提示没有活动 id，不带链接。
     */
    /** 结构化提示按页面 Locale 解析（购物车与结算页共用）。 */
    static List<Map<String, Object>> hints(
            List<CartApi.PromoHint> hints, ComponentProvider.PageContext ctx, ShopMessages i18n) {
        Locale locale = ctx.locale() == null ? Locale.US : Locale.forLanguageTag(ctx.locale());
        List<Map<String, Object>> out = new ArrayList<>();
        for (CartApi.PromoHint h : hints) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("kind", h.kind());
            d.put(
                    "text",
                    h.messageKey() == null ? h.message() : i18n.text(h.messageKey(), h.args(), h.message(), locale));
            d.put("shortfall", money(h.shortfall()));
            // 活动 id（字符串）：买家端据此链接 /search?promotion={id}（“Shop qualifying items”，变更 iteration-5 #760）
            d.put("promotionId", h.promotionId() == null ? null : String.valueOf(h.promotionId()));
            out.add(d);
        }
        return out;
    }

    static List<Map<String, Object>> hints(
            CartApi.CartShopGroup g, ComponentProvider.PageContext ctx, ShopMessages i18n) {
        List<Map<String, Object>> out = hints(g.hints(), ctx, i18n);
        if (!out.isEmpty()) {
            return out;
        }
        for (String text : g.promotionHints()) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("kind", null);
            d.put("text", text);
            d.put("shortfall", null);
            d.put("promotionId", null);
            out.add(d);
        }
        return out;
    }

    /** 店铺分组与行。 */
    @Component
    static class ShopGroups implements ComponentProvider<CartApi.CartResult> {
        private final MerchantApi merchants;
        private final ShopMessages i18n;

        ShopGroups(MerchantApi merchants, ShopMessages i18n) {
            this.merchants = merchants;
            this.i18n = i18n;
        }

        public String pageCode() {
            return "CART";
        }

        public int order() {
            return 10;
        }

        public boolean applies(CartApi.CartResult r, PageContext ctx) {
            return !r.groups().isEmpty();
        }

        public List<PageView.Component> provide(CartApi.CartResult r, PageContext ctx) {
            List<PageView.Component> out = new ArrayList<>();
            Map<Long, MerchantApi.SellerView> sellers = new HashMap<>();
            for (CartApi.CartShopGroup g : r.groups()) {
                MerchantApi.SellerView seller = sellers.computeIfAbsent(g.sellerId(), id -> {
                    try {
                        return merchants.getSeller(id);
                    } catch (RuntimeException e) {
                        return null;
                    }
                });
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("sellerId", String.valueOf(g.sellerId()));
                data.put("shopName", sellerName(g.shopName(), seller));
                data.put("selfOperated", seller != null && seller.selfOperated());
                data.put("promotionHints", CartPageAssembler.hints(g, ctx, i18n));
                Map<String, String> attrs = r.sellerAttrs().get(g.sellerId());
                data.put("deliveryNote", attrs == null ? null : attrs.get("plat.delivery_note"));
                List<PageView.ComponentAction> acts = new ArrayList<>(
                        actions(r.allowedActions(), String.valueOf(g.sellerId()), "sellerId", "SELECT_SHOP"));
                acts.add(new PageView.ComponentAction(
                        "SET_FIELD",
                        Map.of("path", "sellerAttrs." + g.sellerId() + ".plat.delivery_note"),
                        Map.of("value", new PageView.ParamSpec("STRING", null, 240, null, false)),
                        true,
                        null));
                out.add(component(shopId(g.sellerId()), "shopGroup", data, acts));
                for (CartApi.CartLineView l : g.lines()) {
                    out.add(component(
                            lineId(l.lineKey()),
                            "line",
                            line(l),
                            actions(
                                    r.allowedActions(),
                                    l.lineKey(),
                                    "lineKey",
                                    "SELECT",
                                    "UNSELECT",
                                    "CHANGE_QTY",
                                    "CHANGE_SKU",
                                    "CHANGE_LINE_ATTRS",
                                    "REMOVE")));
                }
            }
            return out;
        }
    }

    /** 失效行。 */
    @Component
    static class InvalidLines implements ComponentProvider<CartApi.CartResult> {
        public String pageCode() {
            return "CART";
        }

        public int order() {
            return 20;
        }

        public boolean applies(CartApi.CartResult r, PageContext ctx) {
            return !r.invalidLines().isEmpty();
        }

        public List<PageView.Component> provide(CartApi.CartResult r, PageContext ctx) {
            List<PageView.Component> out = new ArrayList<>();
            out.add(component(
                    "invalid",
                    "invalidLines",
                    Map.of("count", r.invalidLines().size()),
                    actions(r.allowedActions(), "cart", null, "CLEAR_INVALID")));
            for (CartApi.CartLineView l : r.invalidLines()) {
                out.add(component(
                        lineId(l.lineKey()),
                        "line",
                        line(l),
                        actions(r.allowedActions(), l.lineKey(), "lineKey", "REMOVE")));
            }
            return out;
        }
    }

    /** 礼物留言与合计。 */
    @Component
    static class Summary implements ComponentProvider<CartApi.CartResult> {
        public String pageCode() {
            return "CART";
        }

        public int order() {
            return 90;
        }

        public boolean applies(CartApi.CartResult r, PageContext ctx) {
            return true;
        }

        public List<PageView.Component> provide(CartApi.CartResult r, PageContext ctx) {
            Map<String, Object> gift = new LinkedHashMap<>();
            gift.put("label", "Gift message");
            gift.put("value", r.cartAttrs().get("plat.gift_message"));
            PageView.Component giftMessage = component(
                    "field:giftMessage",
                    "fieldInput",
                    gift,
                    List.of(new PageView.ComponentAction(
                            "SET_FIELD",
                            Map.of("path", "cartAttrs.plat.gift_message"),
                            Map.of("value", new PageView.ParamSpec("STRING", null, 240, null, false)),
                            true,
                            null)));
            CartApi.CartSummary s = r.summary();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("selectedCount", s.selectedCount());
            data.put("itemAmount", money(s.itemAmount()));
            data.put("orderPromo", money(s.orderPromo()));
            data.put("estimatedCoupon", money(s.estimatedCoupon()));
            data.put("estimatedSubtotal", money(s.estimatedSubtotal()));
            data.put("saved", money(s.saved()));
            data.put("checkoutEnabled", s.selectedCount() > 0);
            List<ActionPermission> all = r.allowedActions();
            return List.of(
                    giftMessage, component("summary", "summary", data, actions(all, "cart", null, "SELECT_ALL")));
        }
    }

    /** 店铺名；没有店铺名时用商家名。 */
    static String sellerName(String shopName, MerchantApi.SellerView seller) {
        return shopName != null || seller == null ? shopName : seller.name();
    }
}
