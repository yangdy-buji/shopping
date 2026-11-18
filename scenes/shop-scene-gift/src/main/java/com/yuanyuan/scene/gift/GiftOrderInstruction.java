package com.yuanyuan.scene.gift;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.fulfillment.PickInstructionExt;
import com.yuanyuan.spi.scene.SceneExtension;

/** 订单级：礼物订单全单礼品装箱单（平台 SPI 计划 R4 从 fulfillment 移入场景包）。 */
@Extension(point = PickInstructionExt.class, match = "attr:plat.gift_order=true", priority = 10)
public class GiftOrderInstruction extends SceneExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "GIFT ORDER: gift packing slip, no prices";
    }
}
