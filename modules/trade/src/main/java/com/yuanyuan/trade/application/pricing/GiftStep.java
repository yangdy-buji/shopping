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
