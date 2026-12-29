package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 平台自己卖的商品（自营、联营）与平台入驻商家的商品怎么一起付款（iteration-5 #1071）。中国站的货款分别进平台和商家的微信商户号，一次支付
 * 收不了两边，要分开下单；美国站先由平台收款再转给商家，可以一起付。
 */
@Component
class SellerModes {

    private final MerchantApi merchants;

    SellerModes(MerchantApi merchants) {
        this.merchants = merchants;
    }

    void requireNotMixed(TradePriceContext ctx) {
        if (!SiteContext.chinaSite()) {
            return;
        }
        Set<Boolean> kinds = ctx.lines().stream()
                .filter(l -> l.itemType() == ItemType.GOODS)
                .map(l -> marketplace(l.sellerId()))
                .collect(Collectors.toSet());
        if (kinds.size() > 1) {
            throw new BizException(TradeError.TRADE_SELLERS_MIXED);
        }
    }

    boolean marketplace(long sellerId) {
        return merchants.getSeller(sellerId).cooperationMode() == CooperationMode.MARKETPLACE;
    }
}
