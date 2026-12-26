package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.TradePriceContext;

/**
 * 一次结算里有没有测试商品（变更 iteration-5 #1056）。只看买家选的商品行（GOODS），赠品与服务不参与判定；
 * 直接读商品快照上的标签，不依赖定义的传递链，定义读不到时也不会漏标。
 */
final class TestGoods {

    private TestGoods() {}

    static boolean any(TradePriceContext ctx) {
        return ctx.lines().stream().anyMatch(l -> l.itemType() == ItemType.GOODS && isTest(ctx, l));
    }

    /** 测试商品与普通商品混在一起时拒绝：整单要么全是测试单，要么全不是，统计与履约才好处理。 */
    static void requireNotMixed(TradePriceContext ctx) {
        boolean normal = ctx.lines().stream().anyMatch(l -> l.itemType() == ItemType.GOODS && !isTest(ctx, l));
        if (normal && any(ctx)) {
            throw new BizException(TradeError.TRADE_TEST_ITEMS_MIXED);
        }
    }

    private static boolean isTest(TradePriceContext ctx, PriceLine l) {
        OfferSnapshotView o = ctx.facts().offers.get(l.offerId());
        return o != null && ExtAudience.isTest(o.tags());
    }
}
