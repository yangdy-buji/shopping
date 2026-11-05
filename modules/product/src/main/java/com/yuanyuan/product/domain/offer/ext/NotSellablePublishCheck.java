package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.common.ext.Extension;
import com.yuanyuan.product.api.ShelfBlocker;
import org.springframework.stereotype.Component;

/** 被标记不可售（能力 BUYABLE 被拒绝）。 */
@Component
@Extension(point = OfferPublishCheckExt.class, match = "denied:BUYABLE")
public class NotSellablePublishCheck implements OfferPublishCheckExt {

    @Override
    public ShelfBlocker check() {
        return new ShelfBlocker("CAPABILITY_DENIED", "capFlags", "The offer is marked as not sellable.");
    }
}
