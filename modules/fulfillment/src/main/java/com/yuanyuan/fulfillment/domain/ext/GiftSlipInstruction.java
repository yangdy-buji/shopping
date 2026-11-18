package com.yuanyuan.fulfillment.domain.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 行级：买家给这一行选了礼品装箱单；整单已是礼物订单时不重复。 */
@Component
@Extension(point = PickInstructionExt.class, match = "attr:plat.packing_slip=GIFT", priority = 20)
public class GiftSlipInstruction extends PlatformExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return giftOrder ? null : "GIFT SLIP, no prices: " + lineTitle;
    }
}
