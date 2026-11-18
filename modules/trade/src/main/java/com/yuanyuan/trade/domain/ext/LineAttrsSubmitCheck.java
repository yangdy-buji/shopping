package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.LineAttrs;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 扩展属性复核（专题 §7）：必选缺失或非法阻断；定义已废弃的非必选参数只丢弃（是否告知买家见结算 changes，变更 iteration-5 #488）。 */
@Component
@Extension(point = OrderSubmitCheckExt.class, match = "*")
public class LineAttrsSubmitCheck extends PlatformExtension implements OrderSubmitCheckExt {

    @Override
    public ErrorCode check(Map<String, ExtDefinitionView> defs, OfferSnapshotView offer, Map<String, String> attrs) {
        LineAttrs.Check c = LineAttrs.check(defs, offer, attrs);
        if (c.invalid().isEmpty() && c.missing().isEmpty()) {
            return null;
        }
        return c.invalid().isEmpty() ? TradeError.TRADE_EXT_ATTR_REQUIRED : TradeError.TRADE_EXT_ATTR_INVALID;
    }
}
