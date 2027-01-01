package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.FieldWhitelist;
import com.yuanyuan.trade.application.pricing.OfferCheckStep;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSession.Input;
import com.yuanyuan.trade.domain.CheckoutSession.LineInput;
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.user.api.BuyerApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 结算页操作处理器（买赠 N 选 M 返回 CHECKOUT_ACTION_UNSUPPORTED，见 {@link CheckoutService}；选券随迭代 3 切片 2）。
 *
 * <p>约定（专题 09 §4.2–§4.4）：处理器是“输入 → 新输入”的纯变换，只校验与改写 {@link Input}，不计价、不写 Redis；
 * 同批操作依次作用在上一个处理器的输出上，任一抛 {@link CheckoutActionHandler.Invalid} 整批作废（CheckoutService 转为
 * CHECKOUT_ACTION_INVALID 并带操作下标）。重算范围：SET_FIELD 为 NONE（不影响金额，复用上次结果）；PRICE 与 FULL 当前都触发
 * 完整 CONFIRM 重算（区分仅作语义标注，便于以后对 PRICE 跳过选仓预演）。
 * 依赖上次结果（{@code ctx.last()}）的校验——数量上限、分组可选配送方式、AUTO 下已选的券——以最近一次计算为准。
 */
final class CheckoutActionHandlers {

    private CheckoutActionHandlers() {}

    static LineInput line(Input in, String lineKey) {
        return in.line(lineKey)
                .orElseThrow(() -> new CheckoutActionHandler.Invalid(
                        MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "lineGone")));
    }

    static void requireQuantity(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new CheckoutActionHandler.Invalid(
                    MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "quantity"));
        }
    }

    /** 上次计算中该行的最大可买数量（可售量与限购剩余取小）。 */
    static Optional<Quantity> maxOf(CheckoutActionHandler.Context ctx, String lineKey) {
        if (ctx.last() == null) {
            return Optional.empty();
        }
        return ctx.last().groups().stream()
                .flatMap(g -> g.lines().stream())
                .filter(l -> l.lineKey().equals(lineKey))
                .map(CheckoutApi.CheckoutLineView::maxPurchasable)
                .filter(java.util.Objects::nonNull)
                .findFirst();
    }

    /**
     * CHANGE_QTY（FULL）：按可售量与限购剩余截断，记 QTY_CAPPED。
     * 截断而不是报错，是为了数量步进器连续点击时给出“已调到最多可买”的友好结果；上限来自上次计算（LimitCheckStep 的 maxPurchasable），
     * 上次没有上限（如未选地址时未跑 LIMIT_CHECK）就不截断，提交时仍由 LIMIT_EXCEEDED / 库存预占兜底。
     */
    @Component
    static class ChangeQty implements CheckoutActionHandler<CheckoutAction.ChangeQty> {
        public Class<CheckoutAction.ChangeQty> actionType() {
            return CheckoutAction.ChangeQty.class;
        }

        public RecalcScope scope(CheckoutAction.ChangeQty a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.ChangeQty a, Context ctx) {
            requireQuantity(a.quantity());
            line(in, a.lineKey());
            Quantity q = a.quantity();
            List<PriceChange> notices = new ArrayList<>();
            Optional<Quantity> max = maxOf(ctx, a.lineKey());
            if (max.isPresent() && max.get().isPositive() && q.compareTo(max.get()) > 0) {
                q = max.get();
                notices.add(PriceChange.keyed(
                        "QTY_CAPPED", a.lineKey(), MessageText.of("price.change.QTY_CAPPED", String.valueOf(q)), null));
            }
            List<LineInput> lines = in.mutableLines();
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).lineKey().equals(a.lineKey())) {
                    lines.set(i, lines.get(i).withQuantity(q));
                }
            }
            return new Outcome(in.withLines(lines), notices);
        }
    }

    /** CHANGE_SKU（FULL）：只限同产品族、同卖家；目标规格已在会话中则合并（MERGED）；lineKey 不变；不回写购物车。 */
    @Component
    static class ChangeSku implements CheckoutActionHandler<CheckoutAction.ChangeSku> {
        private final OfferInternalApi offers;
        private final com.yuanyuan.trade.application.pricing.OfferAudience audience;

        ChangeSku(OfferInternalApi offers, com.yuanyuan.trade.application.pricing.OfferAudience audience) {
            this.offers = offers;
            this.audience = audience;
        }

        public Class<CheckoutAction.ChangeSku> actionType() {
            return CheckoutAction.ChangeSku.class;
        }

        public RecalcScope scope(CheckoutAction.ChangeSku a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.ChangeSku a, Context ctx) {
            LineInput cur = line(in, a.lineKey());
            if (cur.offerId() == a.newOfferId()) {
                return Outcome.of(in);
            }
            Map<Long, OfferSnapshotView> snaps = new LinkedHashMap<>();
            offers.batchGetOfferSnapshot(List.of(cur.offerId(), a.newOfferId()))
                    .forEach(v -> snaps.put(v.offerId(), v));
            OfferSnapshotView from = snaps.get(cur.offerId());
            OfferSnapshotView to = snaps.get(a.newOfferId());
            if (from == null || to == null || from.familyId() != to.familyId() || from.sellerId() != to.sellerId()) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "sameItemOption"));
            }
            // 与计价同一判定（不传地址，配送限制在重算时再给警告）：下架、gift_only、预售规格不能换入
            if (OfferCheckStep.verdict(to, null) != null
                    || !audience.denied(ctx.userId(), List.of(to)).isEmpty()) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "optionUnavailable"));
            }
            List<LineInput> lines = in.mutableLines();
            Optional<LineInput> same = lines.stream()
                    .filter(l -> l.offerId() == a.newOfferId() && !l.lineKey().equals(a.lineKey()))
                    .findFirst();
            // 目标规格已在会话中：合并到当前行（保留当前 lineKey，前端定位不变），删除另一行
            if (same.isPresent()) {
                lines.removeIf(l -> l.lineKey().equals(same.get().lineKey()));
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).lineKey().equals(a.lineKey())) {
                        lines.set(
                                i,
                                lines.get(i)
                                        .withOffer(a.newOfferId())
                                        .withQuantity(
                                                cur.quantity().plus(same.get().quantity())));
                    }
                }
                return new Outcome(
                        in.withLines(lines),
                        List.of(PriceChange.keyed("MERGED", a.lineKey(), MessageText.of("price.change.MERGED"), null)));
            }
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).lineKey().equals(a.lineKey())) {
                    lines.set(i, lines.get(i).withOffer(a.newOfferId()));
                }
            }
            return Outcome.of(in.withLines(lines));
        }
    }

    /** REMOVE_LINE（FULL）：至少保留一行。 */
    @Component
    static class RemoveLine implements CheckoutActionHandler<CheckoutAction.RemoveLine> {
        public Class<CheckoutAction.RemoveLine> actionType() {
            return CheckoutAction.RemoveLine.class;
        }

        public RecalcScope scope(CheckoutAction.RemoveLine a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.RemoveLine a, Context ctx) {
            line(in, a.lineKey());
            if (in.lines().size() <= 1) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "lastLine"));
            }
            List<LineInput> lines = in.mutableLines();
            lines.removeIf(l -> l.lineKey().equals(a.lineKey()));
            return Outcome.of(in.withLines(lines));
        }
    }

    /** CHANGE_LINE_ATTRS（FULL）：结算页补选或修改行属性。 */
    @Component
    static class ChangeLineAttrs implements CheckoutActionHandler<CheckoutAction.ChangeLineAttrs> {
        private final com.yuanyuan.product.api.OfferInternalApi offers;
        private final com.yuanyuan.config.api.ExtDefinitionQueryApi definitions;

        ChangeLineAttrs(
                com.yuanyuan.product.api.OfferInternalApi offers,
                com.yuanyuan.config.api.ExtDefinitionQueryApi definitions) {
            this.offers = offers;
            this.definitions = definitions;
        }

        public Class<CheckoutAction.ChangeLineAttrs> actionType() {
            return CheckoutAction.ChangeLineAttrs.class;
        }

        public RecalcScope scope(CheckoutAction.ChangeLineAttrs a) {
            return RecalcScope.FULL;
        }

        /** 只改会话、不回写购物车；校验与加购同一套（LineAttrs）。 */
        public Outcome apply(Input in, CheckoutAction.ChangeLineAttrs a, Context ctx) {
            LineInput target = line(in, a.lineKey());
            var snapshots = offers.batchGetOfferSnapshot(List.of(target.offerId()));
            if (snapshots.isEmpty()) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "lineGone"));
            }
            com.yuanyuan.trade.domain.LineAttrs.Check c =
                    com.yuanyuan.trade.domain.LineAttrs.check(definitions.all(), snapshots.getFirst(), a.extAttrs());
            if (!c.invalid().isEmpty() || !c.missing().isEmpty()) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "lineAttrs"));
            }
            return Outcome.of(in.withLines(in.lines().stream()
                    .map(l -> l.lineKey().equals(a.lineKey()) ? l.withExtAttrs(c.kept()) : l)
                    .toList()));
        }
    }

    /**
     * SET_ADDRESS（FULL）：地址须属于本人（用户模块 addressForOrder 校验）；可配送性由重算的配送限制与运费给出警告。
     * 只接受地址簿中的地址 id（结算页新填地址先由前端存入地址簿），会话不保存地址明文。
     * 换地址会改变选仓预演、分组、运费与税，所以是 FULL；原分组上的配送方式由 CheckoutCalculator.inheritShipping 继承。
     */
    @Component
    static class SetAddress implements CheckoutActionHandler<CheckoutAction.SetAddress> {
        private final BuyerApi buyers;

        SetAddress(BuyerApi buyers) {
            this.buyers = buyers;
        }

        public Class<CheckoutAction.SetAddress> actionType() {
            return CheckoutAction.SetAddress.class;
        }

        public RecalcScope scope(CheckoutAction.SetAddress a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.SetAddress a, Context ctx) {
            if (a.address() != null) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "savedAddressOnly"));
            }
            if (a.addressId() == null) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "addressRequired"));
            }
            try {
                buyers.addressForOrder(ctx.userId(), a.addressId());
            } catch (BizException e) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "addressUnavailable"));
            }
            return Outcome.of(in.withAddress(a.addressId()));
        }
    }

    /** SET_SHIPPING（FULL）：校验该分组可选的配送方式；分组键须存在于上次结果（分组已因换仓消失时拒绝，前端按最新结果重选）。 */
    @Component
    static class SetShipping implements CheckoutActionHandler<CheckoutAction.SetShipping> {
        public Class<CheckoutAction.SetShipping> actionType() {
            return CheckoutAction.SetShipping.class;
        }

        public RecalcScope scope(CheckoutAction.SetShipping a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.SetShipping a, Context ctx) {
            if (!SplitPlanner.PHYSICAL_METHODS.contains(a.method())) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "shippingMethodUnavailable"));
            }
            if (ctx.last() != null) {
                CheckoutApi.SplitGroupView g = ctx.last().groups().stream()
                        .filter(x -> x.groupKey().equals(a.groupKey()))
                        .findFirst()
                        .orElseThrow(() ->
                                new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "shipmentGone")));
                if (!g.shippingMethodOptions().contains(a.method())) {
                    throw new Invalid(MessageText.variant(
                            TradeError.CHECKOUT_ACTION_INVALID, "shippingMethodUnavailableForShipment"));
                }
            }
            return Outcome.of(in.withShipping(a.groupKey(), a.method()));
        }
    }

    /** SET_FULFILL_MODE（FULL，cn-#144）：选自提、即时配送须上次计算判定可用；换成别的保留自提的门店与取货人。 */
    @Component
    static class SetFulfillMode implements CheckoutActionHandler<CheckoutAction.SetFulfillMode> {
        public Class<CheckoutAction.SetFulfillMode> actionType() {
            return CheckoutAction.SetFulfillMode.class;
        }

        public RecalcScope scope(CheckoutAction.SetFulfillMode a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.SetFulfillMode a, Context ctx) {
            CheckoutSession.PickupChoice old = in.pickup();
            if (CheckoutAction.SetFulfillMode.DELIVERY.equals(a.mode())) {
                if (ctx.last() != null
                        && ctx.last().pickup() != null
                        && ctx.last().pickup().pickupOnly()) {
                    throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "pickupOnly"));
                }
                return Outcome.of(leavePickup(in).withInstant(false));
            }
            if (CheckoutAction.SetFulfillMode.INSTANT.equals(a.mode())) {
                CheckoutApi.InstantView i =
                        ctx.last() == null ? null : ctx.last().instant();
                if (i == null || i.reason() != null) {
                    throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "instantUnavailable"));
                }
                return Outcome.of(leavePickup(in).withInstant(true));
            }
            CheckoutApi.PickupView p = ctx.last() == null ? null : ctx.last().pickup();
            boolean known = p != null
                    && p.store() != null
                    && p.reason() == null
                    && (a.storeId() == null || a.storeId() == p.store().storeId());
            if (!CheckoutAction.SetFulfillMode.PICKUP.equals(a.mode()) || !known) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "pickupUnavailable"));
            }
            long seller = ctx.last().groups().stream()
                    .filter(CheckoutApi.SplitGroupView::needsShipping)
                    .findFirst()
                    .orElseThrow(() ->
                            new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "pickupUnavailable")))
                    .sellerId();
            return Outcome.of(in.withPickup(new CheckoutSession.PickupChoice(
                            true,
                            seller,
                            p.store().storeId(),
                            old == null ? null : old.name(),
                            old == null ? null : old.phone()))
                    .withInstant(false));
        }

        /** 不再自提，门店与取货人留着。 */
        private static Input leavePickup(Input in) {
            CheckoutSession.PickupChoice old = in.pickup();
            return old == null
                    ? in
                    : in.withPickup(new CheckoutSession.PickupChoice(
                            false, old.sellerId(), old.storeId(), old.name(), old.phone()));
        }
    }

    /** SET_PICKUP_CONTACT（FULL，cn-#144）：取货人姓名 1–32 字、中国大陆手机号。 */
    @Component
    static class SetPickupContact implements CheckoutActionHandler<CheckoutAction.SetPickupContact> {
        public Class<CheckoutAction.SetPickupContact> actionType() {
            return CheckoutAction.SetPickupContact.class;
        }

        public RecalcScope scope(CheckoutAction.SetPickupContact a) {
            return RecalcScope.FULL;
        }

        public Outcome apply(Input in, CheckoutAction.SetPickupContact a, Context ctx) {
            CheckoutSession.PickupChoice c = in.activePickup();
            if (c == null) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "pickupUnavailable"));
            }
            String name = a.name() == null ? "" : a.name().strip();
            String phone = a.phone() == null ? "" : a.phone().replaceAll("[\\s-]", "");
            if (name.isEmpty() || name.length() > 32 || !phone.matches("(\\+?86)?1\\d{10}")) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "pickupContact"));
            }
            return Outcome.of(
                    in.withPickup(new CheckoutSession.PickupChoice(true, c.sellerId(), c.storeId(), name, phone)));
        }
    }

    /**
     * 选券的槽位判定（专题 §4.3 APPLY_COUPON：校验券属于本人且未用，按券类型放入商品券或运费券槽位）。券类型取自营销“我的券”
     * （CheckoutOptionView 没有类型字段，不改 trade api，变更 iteration-3 #65）；从 AUTO 切到 MANUAL 时另一槽位沿用上次自动选中的券。
     */
    static final class CouponSlots {
        private final BuyerCouponApi coupons;

        CouponSlots(BuyerCouponApi coupons) {
            this.coupons = coupons;
        }

        /** 可用券最多读 2000 张（与客服补偿查券同一范围）。 */
        private static final int MAX_OWNED_PAGES = 2000 / PageQuery.MAX_SIZE;

        Map<Long, CouponType> owned(long userId) {
            Map<Long, CouponType> out = new LinkedHashMap<>();
            // 翻页读完可用券（最多 MAX_OWNED_PAGES 页）：PageQuery 上限改为 100 后单页不再覆盖 200 张
            for (int page = 1; page <= MAX_OWNED_PAGES; page++) {
                PageResult<BuyerCouponApi.CouponView> p =
                        coupons.myCoupons(userId, CouponTab.AVAILABLE, new PageQuery(page, PageQuery.MAX_SIZE));
                for (BuyerCouponApi.CouponView c : p.items()) {
                    if (c.status() == CouponStatus.AVAILABLE) {
                        out.put(c.couponId(), c.type());
                    }
                }
                if ((long) page * PageQuery.MAX_SIZE >= p.total()) {
                    break;
                }
            }
            return out;
        }

        /**
         * [商品券, 运费券]：MANUAL 取会话槽位，AUTO 取上次计算中选中的券。
         * 从 AUTO 切到 MANUAL 时以“上次自动选中的券”为起点，买家只换一张券不会让另一张自动选中的券消失。
         */
        static Long[] current(Input in, CheckoutActionHandler.Context ctx, Map<Long, CouponType> owned) {
            if (in.couponMode() == CouponMode.MANUAL) {
                return new Long[] {in.itemCouponId(), in.shippingCouponId()};
            }
            Long[] out = new Long[2];
            if (in.couponMode() == CouponMode.NONE
                    || ctx.last() == null
                    || ctx.last().couponOptions() == null) {
                return out;
            }
            for (CheckoutApi.CouponOptionView o : ctx.last().couponOptions()) {
                CouponType t = owned.get(o.couponId());
                if (o.selected() && t != null) {
                    out[t == CouponType.SHIPPING_OFF ? 1 : 0] = o.couponId();
                }
            }
            return out;
        }
    }

    /** APPLY_COUPON（PRICE）：放入对应槽位，couponMode 置 MANUAL。 */
    @Component
    static class ApplyCoupon implements CheckoutActionHandler<CheckoutAction.ApplyCoupon> {
        private final CouponSlots slots;

        ApplyCoupon(BuyerCouponApi coupons) {
            this.slots = new CouponSlots(coupons);
        }

        public Class<CheckoutAction.ApplyCoupon> actionType() {
            return CheckoutAction.ApplyCoupon.class;
        }

        public RecalcScope scope(CheckoutAction.ApplyCoupon a) {
            return RecalcScope.PRICE;
        }

        public Outcome apply(Input in, CheckoutAction.ApplyCoupon a, Context ctx) {
            Map<Long, CouponType> owned = slots.owned(ctx.userId());
            CouponType type = owned.get(a.couponId());
            if (type == null) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "couponUnavailable"));
            }
            Long[] cur = CouponSlots.current(in, ctx, owned);
            if (type == CouponType.SHIPPING_OFF) {
                cur[1] = a.couponId();
            } else {
                cur[0] = a.couponId();
            }
            return Outcome.of(in.withCoupons(CouponMode.MANUAL, cur[0], cur[1]));
        }
    }

    /** REMOVE_COUPON（PRICE）：清空对应槽位并保持 MANUAL，之后重算不再自动选回。 */
    @Component
    static class RemoveCoupon implements CheckoutActionHandler<CheckoutAction.RemoveCoupon> {
        private final CouponSlots slots;

        RemoveCoupon(BuyerCouponApi coupons) {
            this.slots = new CouponSlots(coupons);
        }

        public Class<CheckoutAction.RemoveCoupon> actionType() {
            return CheckoutAction.RemoveCoupon.class;
        }

        public RecalcScope scope(CheckoutAction.RemoveCoupon a) {
            return RecalcScope.PRICE;
        }

        public Outcome apply(Input in, CheckoutAction.RemoveCoupon a, Context ctx) {
            // MANUAL 时槽位就在会话里，不必查券类型；AUTO / NONE 才需要按“我的券”判断上次选中的券属于哪个槽位
            Map<Long, CouponType> owned = in.couponMode() == CouponMode.MANUAL ? Map.of() : slots.owned(ctx.userId());
            Long[] cur = CouponSlots.current(in, ctx, owned);
            if (Long.valueOf(a.couponId()).equals(cur[0])) {
                cur[0] = null;
            } else if (Long.valueOf(a.couponId()).equals(cur[1])) {
                cur[1] = null;
            } else {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "couponNotApplied"));
            }
            return Outcome.of(in.withCoupons(CouponMode.MANUAL, cur[0], cur[1]));
        }
    }

    /** SET_COUPON_MODE（PRICE）：AUTO（自动选最优）或 NONE（不用券），清空槽位。 */
    @Component
    static class SetCouponMode implements CheckoutActionHandler<CheckoutAction.SetCouponMode> {
        public Class<CheckoutAction.SetCouponMode> actionType() {
            return CheckoutAction.SetCouponMode.class;
        }

        public RecalcScope scope(CheckoutAction.SetCouponMode a) {
            return RecalcScope.PRICE;
        }

        public Outcome apply(Input in, CheckoutAction.SetCouponMode a, Context ctx) {
            if (a.mode() == null || a.mode() == CouponMode.MANUAL) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "couponMode"));
            }
            return Outcome.of(in.withCoupons(a.mode(), null, null));
        }
    }

    /** APPLY_PROMO_CODE（PRICE）：只记入会话，由营销 quote 校验（不占用）；迭代 2 为 SPI 桩。 */
    @Component
    static class ApplyPromoCode implements CheckoutActionHandler<CheckoutAction.ApplyPromoCode> {
        public Class<CheckoutAction.ApplyPromoCode> actionType() {
            return CheckoutAction.ApplyPromoCode.class;
        }

        public RecalcScope scope(CheckoutAction.ApplyPromoCode a) {
            return RecalcScope.PRICE;
        }

        public Outcome apply(Input in, CheckoutAction.ApplyPromoCode a, Context ctx) {
            // 优惠码统一大写、限长与字符集，同码去重并移到末尾（计价只用最后一个，见 CheckoutCalculator.price）
            String code = a.code() == null ? "" : a.code().trim().toUpperCase(java.util.Locale.ROOT);
            if (code.isEmpty() || code.length() > 32 || !code.matches("[A-Z0-9_-]+")) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "promoCodeFormat"));
            }
            List<String> codes = new ArrayList<>(in.promoCodes());
            codes.remove(code);
            codes.add(code);
            return Outcome.of(in.withPromoCodes(codes));
        }
    }

    /** REMOVE_PROMO_CODE（PRICE）。 */
    @Component
    static class RemovePromoCode implements CheckoutActionHandler<CheckoutAction.RemovePromoCode> {
        public Class<CheckoutAction.RemovePromoCode> actionType() {
            return CheckoutAction.RemovePromoCode.class;
        }

        public RecalcScope scope(CheckoutAction.RemovePromoCode a) {
            return RecalcScope.PRICE;
        }

        public Outcome apply(Input in, CheckoutAction.RemovePromoCode a, Context ctx) {
            List<String> codes = new ArrayList<>(in.promoCodes());
            codes.removeIf(c -> c.equalsIgnoreCase(a.code()));
            return Outcome.of(in.withPromoCodes(codes));
        }
    }

    /**
     * SET_FIELD（NONE）：路径须在白名单内（orderAttrs.* / groupAttrs.{groupKey}.*），空串表示清空。
     * 白名单在 checkout_field_whitelist 表（路径模式、长度、类型、正则），防止前端写入任意扩展属性（专题 09 §4.4）。
     * groupAttrs 按 groupKey 存；分组键因换仓变化后，由 CheckoutCalculator 按与配送方式相同的规则（同卖家、同履约类型）继承到新分组，
     * 落单读计算后规范化的输入（iteration-4 #283）。
     */
    @Component
    static class SetField implements CheckoutActionHandler<CheckoutAction.SetField> {
        private final FieldWhitelist whitelist;

        SetField(FieldWhitelist whitelist) {
            this.whitelist = whitelist;
        }

        public Class<CheckoutAction.SetField> actionType() {
            return CheckoutAction.SetField.class;
        }

        public RecalcScope scope(CheckoutAction.SetField a) {
            return RecalcScope.NONE;
        }

        public Outcome apply(Input in, CheckoutAction.SetField a, Context ctx) {
            String path = a.path() == null ? "" : a.path();
            if (!path.startsWith("orderAttrs.") && !path.startsWith("groupAttrs.")) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "fieldNotChangeable"));
            }
            whitelist.validate(path, a.value()).ifPresent(r -> {
                throw new Invalid(r);
            });
            String value = a.value() == null ? "" : a.value();
            Map<String, String> order = new LinkedHashMap<>(in.orderAttrs());
            Map<String, Map<String, String>> group = new LinkedHashMap<>();
            in.groupAttrs().forEach((k, v) -> group.put(k, new LinkedHashMap<>(v)));
            if (path.startsWith("orderAttrs.")) {
                String code = path.substring("orderAttrs.".length());
                if (value.isEmpty()) {
                    order.remove(code);
                } else {
                    order.put(code, value);
                }
            } else {
                String rest = path.substring("groupAttrs.".length());
                int dot = rest.indexOf('.');
                String groupKey = rest.substring(0, dot);
                String code = rest.substring(dot + 1);
                Map<String, String> attrs = group.computeIfAbsent(groupKey, k -> new LinkedHashMap<>());
                if (value.isEmpty()) {
                    attrs.remove(code);
                    if (attrs.isEmpty()) {
                        group.remove(groupKey);
                    }
                } else {
                    attrs.put(code, value);
                }
            }
            return Outcome.of(in.withAttrs(order, group));
        }
    }

    /** TOGGLE_SERVICE（FULL）：校验服务属于该 offer；互斥组内只留一个；旧机回收须搭配上门类服务；INCLUDED 不可去掉。占用释放由 CheckoutServices.normalize 统一处理。 */
    @Component
    static class ToggleService implements CheckoutActionHandler<CheckoutAction.ToggleService> {

        private final CheckoutServices services;

        ToggleService(CheckoutServices services) {
            this.services = services;
        }

        @Override
        public Class<CheckoutAction.ToggleService> actionType() {
            return CheckoutAction.ToggleService.class;
        }

        @Override
        public Outcome apply(CheckoutSession.Input in, CheckoutAction.ToggleService a, Context ctx) {
            CheckoutSession.LineInput line = in.line(a.lineKey())
                    .orElseThrow(
                            () -> new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "lineNotFound")));
            List<com.yuanyuan.product.api.OfferServiceView> bound = services.servicesOf(line.offerId());
            com.yuanyuan.product.api.OfferServiceView target = bound.stream()
                    .filter(s -> s.serviceOfferId() == a.serviceOfferId())
                    .findFirst()
                    .orElseThrow(() ->
                            new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "serviceNotBound")));
            if ("INCLUDED".equals(target.mode())) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "serviceIncluded"));
            }
            List<Long> next = com.yuanyuan.trade.domain.ServiceSelection.toggle(
                    bound, line.services(), a.serviceOfferId(), a.selected());
            if (next == null) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "serviceRequiresOnSite"));
            }
            List<CheckoutSession.LineInput> lines = in.mutableLines();
            lines.replaceAll(l -> l.lineKey().equals(a.lineKey()) ? l.withServices(next) : l);
            return Outcome.of(in.withLines(lines));
        }

        @Override
        public RecalcScope scope(CheckoutAction.ToggleService a) {
            return RecalcScope.FULL;
        }
    }

    /**
     * HOLD_SLOT：调履约 holdSlot（键 = sid + 服务行键，15 分钟），换时段同键替换。设计范围 NONE，这里按 PRICE 重算：
     * 选了时段后 SLOT_REQUIRED 警告要消失、submitToken 要刷新（变更 iteration-5 #122）。
     */
    @Component
    static class HoldSlot implements CheckoutActionHandler<CheckoutAction.HoldSlot> {

        private final CheckoutServices services;
        private final com.yuanyuan.fulfillment.api.ServiceAppointmentApi appointments;

        HoldSlot(CheckoutServices services, com.yuanyuan.fulfillment.api.ServiceAppointmentApi appointments) {
            this.services = services;
            this.appointments = appointments;
        }

        @Override
        public Class<CheckoutAction.HoldSlot> actionType() {
            return CheckoutAction.HoldSlot.class;
        }

        @Override
        public Outcome apply(CheckoutSession.Input in, CheckoutAction.HoldSlot a, Context ctx) {
            boolean valid = false;
            for (CheckoutSession.LineInput l : in.lines()) {
                for (com.yuanyuan.product.api.OfferServiceView s : services.servicesOf(l.offerId())) {
                    boolean on = "INCLUDED".equals(s.mode()) || l.services().contains(s.serviceOfferId());
                    if (on
                            && s.kind().deliveredByProvider()
                            && com.yuanyuan.trade.domain.TradeKeys.serviceLineKey(l.lineKey(), s.serviceOfferId())
                                    .equals(a.serviceLineKey())) {
                        valid = true;
                    }
                }
            }
            if (!valid) {
                throw new Invalid(MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "slotNotApplicable"));
            }
            com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotHoldView v =
                    appointments.holdSlot(new com.yuanyuan.fulfillment.api.ServiceAppointmentApi.HoldSlotCommand(
                            ctx.sid(), a.serviceLineKey(), ctx.userId(), a.slotId(), null, null));
            java.util.Map<String, CheckoutSession.SlotHold> holds = new java.util.LinkedHashMap<>(in.holds());
            holds.put(
                    a.serviceLineKey(),
                    new CheckoutSession.SlotHold(a.serviceLineKey(), v.slotId(), v.holdNo(), v.expiresAt()));
            return Outcome.of(in.withSlotHolds(holds));
        }

        @Override
        public RecalcScope scope(CheckoutAction.HoldSlot a) {
            return RecalcScope.PRICE;
        }
    }
}
