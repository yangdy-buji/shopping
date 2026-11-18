package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import com.yuanyuan.trade.api.TradeError;
import org.springframework.stereotype.Component;

/** 能力位不可加购（商品侧 cap_flags 位 1，由带 CARTABLE = false 的标签物化）。 */
@Component
@Extension(point = CartAddCheckExt.class, match = "denied:CARTABLE")
public class NoCartCapabilityCheck extends PlatformExtension implements CartAddCheckExt {

    @Override
    public MessageText check(OfferSnapshotView offer) {
        return MessageText.of(TradeError.TRADE_CART_NOT_ALLOWED);
    }
}
