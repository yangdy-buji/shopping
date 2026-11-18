package com.yuanyuan.scene.gift;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.fulfillment.PickInstructionExt;
import com.yuanyuan.spi.scene.SceneExtension;

/** 行级：买家给这一行选了礼品装箱单；整单已是礼物订单时不重复（平台 SPI 计划 R4 从 fulfillment 移入场景包）。 */
@Extension(point = PickInstructionExt.class, match = "attr:plat.packing_slip=GIFT", priority = 20)
public class GiftSlipInstruction extends SceneExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return giftOrder ? null : "GIFT SLIP, no prices: " + lineTitle;
    }
}
