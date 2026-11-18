package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 不可加购（CARTABLE 被拒绝）：详情页隐藏加购按钮。 */
@Component
@Extension(point = ProductDisplayExt.class, match = "denied:CARTABLE", priority = 20)
public class NoCartDisplay extends PlatformExtension implements ProductDisplayExt {

    @Override
    public OfferDisplay decorate(OfferDisplay current) {
        return new OfferDisplay(current.priceHidden(), true);
    }
}
