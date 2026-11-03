package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 35 GIFT：按营销 quote 的 giftLines 加 GIFT 行（单价 = 营销 unitValue 原价，等额 GIFT_PROMO 冲减由落账步骤写入），取赠品 offer 的下单快照；
 * 已拆单时赠品行并入触发商品所在分组（赠品同仓已在 quote 前按 previewSourcing 判定，不可配送的赠品已从 quote 中去掉）。
 *
 * <p>补充说明（专题 13-赠品“计价与入账”）：赠品“原价入账、再用等额 GIFT_PROMO 冲为 0”，而不是直接 0 元，原因是售后退主商品时需要知道
 * 赠品价值（退赠或扣回），税务也需要赠品原价与 100% 折扣分别申报。落账在 36 GiftPosting，本步只加行与归组；所有模式都执行。
 *
 * <p>归组口径：本步在 SPLIT（20）之后才加入赠品行，计价时赠品一律跟随触发商品（第一个 triggerLineKey）所在分组，不做异仓判断；
 * 上面“赠品同仓”实际只判定了收货地可配送（OrderPromotionStep.unavailableGifts），没有判定与主商品同仓。
 * 赠品异仓单独成组（OWN_GROUP）只发生在落单时用 sourceAndLock 实际分配重拆（SplitPlanner）。
 */
@Component
public class GiftStep implements PriceStep {

    private final OfferInternalApi offers;

    GiftStep(OfferInternalApi offers) {
        this.offers = offers;
    }

    @Override
    public int order() {
        return StepOrder.GIFT;
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<PromotionQuote.GiftLine> gifts =
                ctx.promotionQuote().map(PromotionQuote::giftLines).orElse(List.of());
        if (gifts.isEmpty()) {
            return;
        }
        List<Long> missing = gifts.stream()
                .map(PromotionQuote.GiftLine::offerId)
                .distinct()
                .filter(id -> !t.facts().offers.containsKey(id))
                .toList();
        if (!missing.isEmpty()) {
            offers.batchGetOfferSnapshot(missing).forEach(v -> t.facts().offers.put(v.offerId(), v));
        }
        List<SplitGroup> groups = new ArrayList<>(ctx.groups());
        for (PromotionQuote.GiftLine g : gifts) {
            OfferSnapshotView o = t.facts().offers.get(g.offerId());
            String parent =
                    g.triggerLineKeys().isEmpty() ? null : g.triggerLineKeys().getFirst();
            PriceLine trigger = parent == null ? null : ctx.line(parent).orElse(null);
            // 行键用营销的 giftLineKey（提交时营销 lock / dropGift 也按它识别赠品行）；单价与标准价都取营销给出的 unitValue，
            // priceSource = GIFT、priceVersion = 0（赠品价值由活动决定，不参与价格版本比对）。快照缺失时卖家回落到触发行或自营卖家 1
            ctx.addLine(new PriceLine(
                    g.giftLineKey(),
                    o != null ? o.sellerId() : trigger == null ? 1L : trigger.sellerId(),
                    o != null ? o.productId() : 0L,
                    g.offerId(),
                    null,
                    ItemType.GIFT,
                    parent,
                    null,
                    o == null || o.saleMode() == null ? null : o.saleMode().name(),
                    g.promotionId(),
                    g.quantity(),
                    o != null
                            ? o.fulfillmentType()
                            : trigger == null ? FulfillmentType.PHYSICAL : trigger.fulfillmentType(),
                    o == null ? null : o.taxCode(),
                    o == null ? null : o.freightTemplateId(),
                    o == null ? null : o.weightLb(),
                    g.unitValue(),
                    g.unitValue(),
                    "GIFT",
                    0));
            // 把赠品行追加到触发行所在分组（SplitGroup 不可变，重建一份）；未拆单（DISPLAY / CART）时 groups 为空，不归组
            for (int i = 0; i < groups.size(); i++) {
                SplitGroup sg = groups.get(i);
                if (parent != null
                        && sg.lineKeys().contains(parent)
                        && !sg.lineKeys().contains(g.giftLineKey())) {
                    List<String> keys = new ArrayList<>(sg.lineKeys());
                    keys.add(g.giftLineKey());
                    groups.set(
                            i,
                            new SplitGroup(
                                    sg.groupKey(),
                                    sg.sellerId(),
                                    sg.fulfillmentType(),
                                    sg.warehouseId(),
                                    sg.shipFromZip(),
                                    sg.shipFromState(),
                                    sg.deliveryBy(),
                                    sg.shippingMethod(),
                                    List.copyOf(keys)));
                }
            }
        }
        if (!groups.isEmpty()) {
            ctx.setGroups(groups);
        }
    }
}
