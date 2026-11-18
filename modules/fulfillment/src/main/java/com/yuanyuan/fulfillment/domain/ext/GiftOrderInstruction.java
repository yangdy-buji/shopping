package com.yuanyuan.fulfillment.domain.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 订单级：礼物订单全单礼品装箱单。 */
@Component
@Extension(point = PickInstructionExt.class, match = "attr:plat.gift_order=true", priority = 10)
public class GiftOrderInstruction extends PlatformExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "GIFT ORDER: gift packing slip, no prices";
    }
}
