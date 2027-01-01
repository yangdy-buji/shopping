package com.yuanyuan.web.buyer.page;

import static com.yuanyuan.web.buyer.page.PageSupport.GROUP;
import static com.yuanyuan.web.buyer.page.PageSupport.actions;
import static com.yuanyuan.web.buyer.page.PageSupport.component;
import static com.yuanyuan.web.buyer.page.PageSupport.groupId;
import static com.yuanyuan.web.buyer.page.PageSupport.lineId;
import static com.yuanyuan.web.buyer.page.PageSupport.money;
import static com.yuanyuan.web.buyer.page.PageSupport.noteId;
import static com.yuanyuan.web.buyer.page.PageSupport.qty;
import static com.yuanyuan.web.buyer.page.PageSupport.shippingId;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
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
 * 结算页组件树（专题“结算页与购物车组件化协议”§5）：address / shopGroup（行、配送方式、配送备注）/ coupon / promoCode / giftOptions / summary /
 * riskChallenge / submitBar；警告与变化作为 messages。交易不感知页面结构，这里不计算金额，可执行操作原样来自交易 allowedActions。
 */
@Component
public class CheckoutPageAssembler {

    private final List<ComponentProvider<CheckoutApi.CheckoutResult>> providers;
    private final ShopMessages messages;

    CheckoutPageAssembler(List<ComponentProvider<CheckoutApi.CheckoutResult>> providers, ShopMessages messages) {
        this.providers = providers.stream()
                .filter(p -> "CHECKOUT".equals(p.pageCode()))
                .sorted(Comparator.comparingInt(ComponentProvider::order))
                .toList();
        this.messages = messages;
    }

    public PageView assemble(CheckoutApi.CheckoutResult result, ComponentProvider.PageContext ctx) {
        CheckoutApi.CheckoutResult r = localized(result, ctx.locale());
        Map<String, PageView.Component> components = new LinkedHashMap<>();
        Map<String, List<String>> children = new LinkedHashMap<>();
        List<String> root = new ArrayList<>();
        Map<String, String> parentOf = new HashMap<>();
        for (CheckoutApi.SplitGroupView g : r.groups()) {
            g.lines().forEach(l -> parentOf.put(lineId(l.lineKey()), groupId(g.groupKey())));
            parentOf.put(shippingId(g.groupKey()), groupId(g.groupKey()));
            parentOf.put(noteId(g.groupKey()), groupId(g.groupKey()));
        }
        for (ComponentProvider<CheckoutApi.CheckoutResult> p : providers) {
            if (!p.applies(r, ctx)) {
                continue;
            }
            for (PageView.Component c : p.provide(r, ctx)) {
                components.put(c.id(), c);
                String parent = parentOf.get(c.id());
                if (parent != null) {
                    children.computeIfAbsent(parent, k -> new ArrayList<>()).add(c.id());
                } else {
                    root.add(c.id());
                }
            }
        }
        children.put("page", root);
        List<PageView.PageMessage> messages = new ArrayList<>();
        for (PriceWarning w : r.warnings()) {
            messages.add(new PageView.PageMessage(
                    w.blocking() ? "BLOCK" : "WARN", w.code(), w.message(), componentOf(w.lineKey())));
        }
        for (CheckoutApi.PriceChange c : r.changes()) {
            messages.add(new PageView.PageMessage(
                    "INFO", c.code(), c.message(), c.lineKey() == null ? null : lineId(c.lineKey())));
        }
        return new PageView(
                "CHECKOUT",
                r.sid(),
                r.version(),
                r.requestSeq(),
                components,
                new PageView.Hierarchy("page", children),
                messages);
    }

    /**
     * 计价警告文案按页面 Locale 解析（提示文案 I18N #233）：key → 警告自带的英文 message → 通用文案；
     * 之后 messages 与 submitBar.blockReason 都取解析后的 message。第二阶段 · 交易（iteration-4 #291、#292）追加：
     * 结算变化提示（PriceChange，price.change.*）与优惠码校验结果（PromoCodeView）同样按 key 解析；没有 key 的旧数据原样展示。
     */
    CheckoutApi.CheckoutResult localized(CheckoutApi.CheckoutResult r, String languageTag) {
        Locale locale = languageTag == null ? Locale.US : Locale.forLanguageTag(languageTag);
        List<PriceWarning> warnings = r.warnings() == null
                ? null
                : r.warnings().stream()
                        .map(w -> new PriceWarning(
                                w.code(),
                                w.lineKey(),
                                messages.text(w.messageKey(), w.args(), w.message(), locale),
                                w.blocking(),
                                w.messageKey(),
                                w.args()))
                        .toList();
        List<CheckoutApi.PriceChange> changes = r.changes() == null
                ? null
                : r.changes().stream()
                        .map(c -> c.messageKey() == null
                                ? c
                                : new CheckoutApi.PriceChange(
                                        c.code(),
                                        c.lineKey(),
                                        messages.text(c.messageKey(), c.args(), c.message(), locale),
                                        c.amountDelta(),
                                        c.messageKey(),
                                        c.args()))
                        .toList();
        List<CheckoutApi.PromoCodeView> promoCodes = r.promoCodes() == null
                ? null
                : r.promoCodes().stream()
                        .map(p -> p.messageKey() == null
                                ? p
                                : new CheckoutApi.PromoCodeView(
                                        p.code(),
                                        p.valid(),
                                        messages.text(p.messageKey(), p.args(), p.message(), locale),
                                        p.messageKey(),
                                        p.args()))
                        .toList();
        return new CheckoutApi.CheckoutResult(
                r.sid(),
                r.source(),
                r.version(),
                r.expireAt(),
                r.submitToken(),
                r.addressId(),
                r.shipTo(),
                r.groups(),
                r.price(),
                r.couponOptions(),
                promoCodes,
                warnings,
                r.riskChallenge(),
                r.requestSeq(),
                changes,
                r.allowedActions(),
                r.serviceOptions(),
                r.slotPickers(),
                r.pickup(),
                r.instant());
    }

    /** 文案 key 按 Locale 解析（TRADE_SUBMIT_BLOCKED 的 details.reasonKey 等），缺 key 用 fallback。 */
    public String text(String key, List<String> args, String fallback, Locale locale) {
        return messages.text(key, args, fallback, locale);
    }

    static String componentOf(String lineKey) {
        if (lineKey == null) {
            return null;
        }
        if (lineKey.startsWith(GROUP)) {
            return lineKey;
        }
        if (lineKey.startsWith("seller:")) {
            return null;
        }
        return lineId(lineKey);
    }

    static Map<String, Object> receiver(ReceiverSnapshot s) {
        if (s == null) {
            return null;
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", s.name());
        d.put("line1", s.line1());
        d.put("line2", s.line2());
        d.put("city", s.city());
        d.put("state", s.state());
        d.put("zip", s.zip());
        d.put("country", s.country());
        d.put("phone", s.phone());
        // 中国地址才有（cn-#24）；美国站组件数据形状不变
        if (s.district() != null) {
            d.put("district", s.district());
        }
        if (s.regionCode() != null) {
            d.put("regionCode", s.regionCode());
        }
        return d;
    }

    @Component
    static class Address implements ComponentProvider<CheckoutApi.CheckoutResult> {
        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 10;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return true;
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("addressId", r.addressId() == null ? null : String.valueOf(r.addressId()));
            // 自提时收货快照是门店地址，不当作买家的收货地址展示（cn-#144）
            d.put("shipTo", r.pickupSelected() ? null : receiver(r.shipTo()));
            return List.of(
                    component("address", "address", d, actions(r.allowedActions(), "address", null, "SET_ADDRESS")));
        }
    }

    /** 快递配送 / 到店自提（cn-#144）；没有可自提的门店时不出现，旧客户端忽略这个组件，仍为快递。 */
    @Component
    static class FulfillMode implements ComponentProvider<CheckoutApi.CheckoutResult> {
        private final ShopMessages i18n;

        FulfillMode(ShopMessages i18n) {
            this.i18n = i18n;
        }

        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 5;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return r.pickup() != null || r.instant() != null;
        }

        /** 没有自提门店、只有即时配送时，自提相关的键不下发（pickupAvailable = false）。 */
        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            CheckoutApi.PickupView p = r.pickup();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("mode", r.selectedMode());
            d.put("pickupAvailable", p != null && p.reason() == null);
            if (p != null) {
                pickup(d, p, ctx);
            }
            if (r.instant() != null) {
                d.put("instant", instant(r.instant(), ctx));
            }
            List<PageView.ComponentAction> acts =
                    new ArrayList<>(actions(r.allowedActions(), "fulfillMode", null, "SET_FULFILL_MODE"));
            acts.addAll(actions(r.allowedActions(), "pickupContact", null, "SET_PICKUP_CONTACT"));
            return List.of(component("fulfillMode", "fulfillMode", d, acts));
        }

        private void pickup(Map<String, Object> d, CheckoutApi.PickupView p, PageContext ctx) {
            d.put("pickupOnly", p.pickupOnly());
            d.put("reasonCode", p.reason());
            d.put(
                    "reason",
                    reason(
                            p.pickupOnly() ? "price.warning.PICKUP_ONLY." : "price.warning.PICKUP_UNAVAILABLE.",
                            p.reason(),
                            ctx));
            d.put("shortLineKeys", p.shortLineKeys());
            d.put("selfService", p.selfService());
            d.put("contactName", p.contactName());
            d.put("contactPhone", p.contactPhone());
            d.put("requiredTerms", p.selected() ? List.of(CheckoutApi.PICKUP_TERMS) : List.of());
            d.put("store", store(p.store()));
        }

        /** 同城即时配送（cn-#170）：不能送也下发，页面置灰并写原因。 */
        private Map<String, Object> instant(CheckoutApi.InstantView i, PageContext ctx) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("available", i.reason() == null);
            m.put("reasonCode", i.reason());
            m.put("reason", reason("price.warning.INSTANT_UNAVAILABLE.", i.reason(), ctx));
            m.put("lineKeys", i.lineKeys());
            m.put("storeName", i.storeName());
            m.put("distanceMeters", i.distanceMeters());
            m.put("fee", money(i.fee()));
            m.put("minAmount", money(i.minAmount()));
            m.put("readyAt", i.readyAt() == null ? null : i.readyAt().toString());
            return m;
        }

        private String reason(String prefix, String code, PageContext ctx) {
            return code == null
                    ? null
                    : i18n.text(
                            prefix + code,
                            List.of(),
                            null,
                            ctx.locale() == null ? Locale.US : Locale.forLanguageTag(ctx.locale()));
        }

        private static Map<String, Object> store(com.yuanyuan.fulfillment.api.PickupApi.PickupStore s) {
            if (s == null) {
                return null;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("storeId", String.valueOf(s.storeId()));
            m.put("name", s.name());
            m.put("state", s.state());
            m.put("city", s.city());
            m.put("district", s.district());
            m.put("line1", s.line1());
            m.put("phone", s.phone());
            m.put("businessHours", s.businessHours());
            m.put("staffedHours", s.staffedHours());
            m.put("closedDates", s.closedDates());
            m.put("readyAt", String.valueOf(s.readyAt()));
            m.put(
                    "cancelUntil",
                    s.cancelUntil() == null ? null : s.cancelUntil().toString());
            m.put("selfMaxAmount", money(s.selfMaxAmount()));
            m.put("note", s.note());
            m.put("longitude", s.place().longitude());
            m.put("latitude", s.place().latitude());
            m.put("photos", s.place().photos());
            return m;
        }
    }

    @Component
    static class Groups implements ComponentProvider<CheckoutApi.CheckoutResult> {
        private final MerchantApi merchants;
        private final ShopMessages i18n;

        Groups(MerchantApi merchants, ShopMessages i18n) {
            this.merchants = merchants;
            this.i18n = i18n;
        }

        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 20;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return !r.groups().isEmpty();
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            List<PageView.Component> out = new ArrayList<>();
            Map<Long, MerchantApi.SellerView> sellers = new HashMap<>();
            int index = 0;
            for (CheckoutApi.SplitGroupView g : r.groups()) {
                index++;
                MerchantApi.SellerView seller = sellers.computeIfAbsent(g.sellerId(), id -> {
                    try {
                        return merchants.getSeller(id);
                    } catch (RuntimeException e) {
                        return null;
                    }
                });
                out.add(groupComponent(g, index, seller, ctx));
                for (CheckoutApi.CheckoutLineView l : g.lines()) {
                    out.add(lineComponent(r, l));
                }
                if (g.needsShipping() && !r.pickupSelected()) {
                    out.add(shippingComponent(r, g));
                }
                out.add(noteComponent(r, g));
            }
            return out;
        }

        /** 店铺分组头：序号、商家与店铺名、履约方式、发货地与包邮凑单提示。 */
        private PageView.Component groupComponent(
                CheckoutApi.SplitGroupView g, int index, MerchantApi.SellerView seller, PageContext ctx) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("groupKey", g.groupKey());
            d.put("index", index);
            d.put("sellerId", String.valueOf(g.sellerId()));
            d.put("shopName", CartPageAssembler.sellerName(g.shopName(), seller));
            d.put("selfOperated", seller != null && seller.selfOperated());
            d.put("fulfillmentType", g.fulfillmentType());
            d.put("deliveryBy", g.deliveryBy());
            // 发货地按请求语言（中国站“浙江省发货”，美国站“Ships from NJ”；cn-#55），没有仓库州省时沿用交易给的英文兜底
            d.put(
                    "warehouseDisplayName",
                    g.warehouseState() == null
                            ? g.warehouseDisplayName()
                            : i18n.text(
                                    "checkout.group.shipsFrom",
                                    List.of(g.warehouseState()),
                                    g.warehouseDisplayName(),
                                    ctx.locale() == null ? Locale.US : Locale.forLanguageTag(ctx.locale())));
            d.put("needsShipping", g.needsShipping());
            // 包邮凑单提示（变更 iteration-5 #544），与购物车同形、同一套 Locale 解析
            d.put("promotionHints", CartPageAssembler.hints(g.hints(), ctx, i18n));
            return component(groupId(g.groupKey()), "shopGroup", d, List.of());
        }

        /** 结算行：商品、规格属性、价格与数量，带改数量 / 换规格 / 删行动作。 */
        private static PageView.Component lineComponent(CheckoutApi.CheckoutResult r, CheckoutApi.CheckoutLineView l) {
            Map<String, Object> ld = new LinkedHashMap<>();
            ld.put("lineKey", l.lineKey());
            ld.put("itemType", l.itemType().name());
            ld.put("offerId", String.valueOf(l.offerId()));
            // 小程序换规格要商品与商品族 id（审计 S2，cn-#58）；id 一律字符串，商品已下线时 familyId 为 null
            ld.put("productId", String.valueOf(l.productId()));
            ld.put("familyId", l.familyId() == null ? null : String.valueOf(l.familyId()));
            ld.put("title", l.title());
            ld.put("image", l.image());
            ld.put("saleAttrs", l.saleAttrs().stream().map(SaleAttr::value).toList());
            ld.put("extAttrs", l.extAttrs() == null ? Map.of() : l.extAttrs());
            ld.put("attrOptions", PageSupport.attrOptions(l.attrOptions()));
            ld.put("unresolvedAttrs", l.unresolvedAttrs());
            ld.put("unitPrice", money(l.unitPrice()));
            ld.put("regularPrice", money(l.regularPrice()));
            ld.put("quantity", qty(l.quantity()));
            ld.put("itemAmount", money(l.itemAmount()));
            ld.put("discount", money(l.discount()));
            ld.put("payAmount", money(l.payAmount()));
            ld.put("maxPurchasable", qty(l.maxPurchasable()));
            if (l.returnable() != null) {
                // 中国站结算页据此标“不支持七天无理由”（C4-2c，cn-#45）
                ld.put("returnable", l.returnable());
            }
            if (l.qualityHours() != null) {
                // 生鲜：下单前写明多少小时内可按质量问题申请仅退款（cn-#145）
                ld.put("qualityHours", l.qualityHours());
            }
            return component(
                    lineId(l.lineKey()),
                    "line",
                    ld,
                    actions(
                            r.allowedActions(),
                            l.lineKey(),
                            "lineKey",
                            "CHANGE_QTY",
                            "CHANGE_SKU",
                            "CHANGE_LINE_ATTRS",
                            "REMOVE_LINE"));
        }

        /** 配送方式（只对需要发货的分组）：可选方式、已选方式、运费与预计送达。 */
        private static PageView.Component shippingComponent(
                CheckoutApi.CheckoutResult r, CheckoutApi.SplitGroupView g) {
            Map<String, Object> sd = new LinkedHashMap<>();
            sd.put("options", g.shippingMethodOptions());
            sd.put("method", g.shippingMethod());
            sd.put("freight", money(g.freight()));
            if (g.deliveryEstimate() != null) {
                Map<String, Object> est = new LinkedHashMap<>();
                est.put("earliest", String.valueOf(g.deliveryEstimate().earliest()));
                est.put("latest", String.valueOf(g.deliveryEstimate().latest()));
                if (g.deliveryEstimate().carrierCode() != null) {
                    est.put("carrierCode", g.deliveryEstimate().carrierCode());
                }
                sd.put("estimate", est);
            }
            return component(
                    shippingId(g.groupKey()),
                    "shipping",
                    sd,
                    actions(r.allowedActions(), g.groupKey(), "groupKey", "SET_SHIPPING"));
        }

        /** 分组的配送备注输入框。 */
        private static PageView.Component noteComponent(CheckoutApi.CheckoutResult r, CheckoutApi.SplitGroupView g) {
            String notePath = "groupAttrs." + g.groupKey() + ".plat.delivery_note";
            return component(
                    noteId(g.groupKey()),
                    "fieldInput",
                    Map.of("label", "Delivery note"),
                    actions(r.allowedActions(), notePath, null, "SET_FIELD"));
        }
    }

    /** 券候选（商品券与运费券两个槽位合在一个列表，交易按券类型放槽位）、选券模式（SET_COUPON_MODE 的 constraints.mode）、不可用原因。 */
    @Component
    static class Coupon implements ComponentProvider<CheckoutApi.CheckoutResult> {
        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 45;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return true;
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            List<Map<String, Object>> options = new ArrayList<>();
            List<PageView.ComponentAction> acts =
                    new ArrayList<>(actions(r.allowedActions(), "coupon", null, "SET_COUPON_MODE"));
            for (CheckoutApi.CouponOptionView o :
                    r.couponOptions() == null ? List.<CheckoutApi.CouponOptionView>of() : r.couponOptions()) {
                String id = String.valueOf(o.couponId());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("couponId", id);
                m.put("name", o.name());
                m.put("discount", money(o.discount()));
                m.put("selected", o.selected());
                m.put("usable", o.usable());
                m.put("unusableReason", o.unusableReason());
                options.add(m);
                acts.addAll(actions(r.allowedActions(), id, "couponId", "APPLY_COUPON", "REMOVE_COUPON"));
            }
            String mode = r.allowedActions().stream()
                    .filter(a -> "SET_COUPON_MODE".equals(a.actionType()) && a.constraints() != null)
                    .map(a -> String.valueOf(a.constraints().getOrDefault("mode", "AUTO")))
                    .findFirst()
                    .orElse("AUTO");
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("mode", mode);
            data.put("options", options);
            data.put("discount", r.price() == null ? null : money(r.price().coupon()));
            return List.of(component("coupon", "coupon", data, acts));
        }
    }

    @Component
    static class PromoAndGift implements ComponentProvider<CheckoutApi.CheckoutResult> {
        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 50;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return true;
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            List<Map<String, Object>> codes = new ArrayList<>();
            List<PageView.ComponentAction> acts =
                    new ArrayList<>(actions(r.allowedActions(), "promoCode", null, "APPLY_PROMO_CODE"));
            for (CheckoutApi.PromoCodeView p : r.promoCodes()) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("code", p.code());
                c.put("valid", p.valid());
                c.put("message", p.message());
                codes.add(c);
                acts.addAll(actions(r.allowedActions(), p.code(), "code", "REMOVE_PROMO_CODE"));
            }
            List<PageView.ComponentAction> gift = new ArrayList<>();
            gift.addAll(actions(r.allowedActions(), "orderAttrs.plat.gift_order", null, "SET_FIELD"));
            gift.addAll(actions(r.allowedActions(), "orderAttrs.plat.gift_message", null, "SET_FIELD"));
            return List.of(
                    component("promoCode", "promoCode", Map.of("codes", codes), acts),
                    component("giftOptions", "fieldInput", Map.of("label", "This is a gift"), gift));
        }
    }

    /** 服务选项与上门时段（专题 09 service / slotPicker 组件，迭代 6 切片 6A）：操作 TOGGLE_SERVICE、HOLD_SLOT。 */
    @Component
    static class Services implements ComponentProvider<CheckoutApi.CheckoutResult> {
        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 45;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return r.serviceOptions() != null && !r.serviceOptions().isEmpty();
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            List<Map<String, Object>> options = new ArrayList<>();
            for (CheckoutApi.CheckoutServiceOption o : r.serviceOptions()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("lineKey", o.lineKey());
                m.put("serviceOfferId", String.valueOf(o.serviceOfferId()));
                m.put("kind", o.kind());
                m.put("title", o.title());
                m.put("mode", o.mode());
                m.put("unitPrice", money(o.unitPrice()));
                m.put("selected", o.selected());
                m.put("covered", o.covered());
                m.put("requiresSlot", o.requiresSlot());
                m.put("exclusiveGroup", o.exclusiveGroup());
                m.put("includes", o.includes());
                m.put("excludes", o.excludes());
                m.put("completedServiceRefund", o.completedServiceRefund());
                options.add(m);
            }
            List<Map<String, Object>> pickers = new ArrayList<>();
            for (CheckoutApi.SlotPickerView p :
                    r.slotPickers() == null ? List.<CheckoutApi.SlotPickerView>of() : r.slotPickers()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("serviceLineKey", p.serviceLineKey());
                m.put("serviceName", p.serviceName());
                m.put("selectedSlotId", p.selectedSlotId() == null ? null : String.valueOf(p.selectedSlotId()));
                m.put(
                        "slots",
                        p.slots().stream()
                                .map(x -> {
                                    Map<String, Object> y = new LinkedHashMap<>();
                                    y.put("slotId", String.valueOf(x.slotId()));
                                    y.put("date", x.date().toString());
                                    y.put("windowCode", x.windowCode());
                                    y.put("start", x.start().toString());
                                    y.put("end", x.end().toString());
                                    y.put("timeZone", x.timeZone());
                                    y.put("available", x.available());
                                    return y;
                                })
                                .toList());
                pickers.add(m);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("options", options);
            data.put("slotPickers", pickers);
            return List.of(component("services", "serviceOptions", data, List.of()));
        }
    }

    @Component
    static class Summary implements ComponentProvider<CheckoutApi.CheckoutResult> {
        public String pageCode() {
            return "CHECKOUT";
        }

        public int order() {
            return 90;
        }

        public boolean applies(CheckoutApi.CheckoutResult r, PageContext ctx) {
            return true;
        }

        public List<PageView.Component> provide(CheckoutApi.CheckoutResult r, PageContext ctx) {
            List<PageView.Component> out = new ArrayList<>();
            Map<String, Object> s = new LinkedHashMap<>();
            if (r.price() != null) {
                s.put("itemAmount", money(r.price().itemAmount()));
                s.put("orderPromo", money(r.price().orderPromo()));
                s.put("coupon", money(r.price().coupon()));
                s.put("freight", money(r.price().freight()));
                s.put("shippingDiscount", money(r.price().shippingDiscount()));
                s.put("tax", money(r.price().tax()));
                s.put("regulatoryFee", money(r.price().regulatoryFee()));
                s.put("payAmount", money(r.price().payAmount()));
                s.put("saved", money(r.price().saved()));
            }
            out.add(component("summary", "summary", s, List.of()));
            if (r.riskChallenge() != null) {
                Map<String, Object> rc = new LinkedHashMap<>();
                rc.put("type", r.riskChallenge().type());
                rc.put("siteKey", r.riskChallenge().siteKey());
                out.add(component("riskChallenge", "riskChallenge", rc, List.of()));
            }
            boolean blocked = r.warnings().stream().anyMatch(PriceWarning::blocking);
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("payAmount", r.price() == null ? null : money(r.price().payAmount()));
            bar.put("orderCount", r.groups().size());
            bar.put("submittable", !blocked);
            bar.put("submitToken", r.submitToken());
            bar.put(
                    "blockReason",
                    r.warnings().stream()
                            .filter(PriceWarning::blocking)
                            .map(PriceWarning::message)
                            .findFirst()
                            .orElse(null));
            out.add(component(
                    "submitBar",
                    "submitBar",
                    bar,
                    List.of(new PageView.ComponentAction(
                            "SUBMIT",
                            Map.of("submitToken", r.submitToken() == null ? "" : r.submitToken()),
                            Map.of(),
                            !blocked,
                            blocked ? (String) bar.get("blockReason") : null))));
            return out;
        }
    }
}
