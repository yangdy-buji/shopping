package com.yuanyuan.product.application.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import java.util.Collection;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * offer 归属与可设价校验（经模块内端口 {@link PricedOfferLookup}，不读 offer 表）：
 * 不存在或不属于该商家 → PRICE_OFFER_NOT_FOUND（不暴露他人 offer）；待审核产品（productId 为空）或 BANNED → 不可设价。
 */
@Component
class PricedOffers {

    static final String BANNED = "BANNED";
    static final String ON_SHELF = "ON_SHELF";

    private final PricedOfferLookup lookup;

    PricedOffers(PricedOfferLookup lookup) {
        this.lookup = lookup;
    }

    Map<Long, PricedOffer> find(Collection<Long> offerIds) {
        return lookup.find(offerIds);
    }

    Map<Long, PricedOffer> findByProducts(Collection<Long> productIds) {
        return lookup.findByProducts(productIds);
    }

    /** 读：存在且属于该商家。 */
    PricedOffer owned(long sellerId, long offerId) {
        return owned(sellerId, offerId, lookup.find(java.util.List.of(offerId)));
    }

    static PricedOffer owned(long sellerId, long offerId, Map<Long, PricedOffer> found) {
        PricedOffer o = found.get(offerId);
        if (o == null || o.sellerId() != sellerId) {
            throw new BizException(PriceError.PRICE_OFFER_NOT_FOUND);
        }
        return o;
    }

    /** 写：存在、属于该商家、已绑定产品且未被禁售。 */
    static PricedOffer priceable(long sellerId, long offerId, Map<Long, PricedOffer> found) {
        PricedOffer o = owned(sellerId, offerId, found);
        if (o.productId() == null || BANNED.equals(o.status())) {
            throw new BizException(PriceError.PRICE_OFFER_NOT_PRICEABLE);
        }
        return o;
    }

    PricedOffer priceable(long sellerId, long offerId) {
        return priceable(sellerId, offerId, lookup.find(java.util.List.of(offerId)));
    }
}
