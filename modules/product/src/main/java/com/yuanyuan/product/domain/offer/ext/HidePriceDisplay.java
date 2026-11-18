package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 隐藏价格（SHOW_PRICE 被拒绝）：买家端不输出价格（含 JSON-LD）。 */
@Component
@Extension(point = ProductDisplayExt.class, match = "denied:SHOW_PRICE", priority = 10)
public class HidePriceDisplay extends PlatformExtension implements ProductDisplayExt {

    @Override
    public OfferDisplay decorate(OfferDisplay current) {
        return new OfferDisplay(true, current.addToCartDenied());
    }
}
